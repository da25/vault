import type { ApiProblem, CsrfHeaders } from "./api/vault.schemas.ts";

const REQUEST_ID_HEADER = "X-Request-ID";
const VAULT_BUILD_HEADER = "X-Vault-Build";
const CSRF_INVALID_HEADER = "X-Vault-Csrf-Invalid";
const REQUEST_ID_PATTERN = /^[0-9a-f]{16}$/;
const BUILD_SHA_PATTERN = /^(dev|[0-9a-f]{7,64})$/;
const COMMIT_SHA_PATTERN = /^[0-9a-f]{7,64}$/;
const DEV_BUILD_SHA = "dev";
const SHORT_SHA_LENGTH = 7;
const REPO_COMMIT_BASE_URL = "https://github.com/da25/vault/commit/";

let backendBuildSha: string | null = null;
const backendBuildListeners = new Set<() => void>();

function parseBuildSha(raw: string | null | undefined): string | null {
  const trimmed = raw?.trim();
  return trimmed && BUILD_SHA_PATTERN.test(trimmed) ? trimmed : null;
}

function recordBackendBuild(response: Response): void {
  const build = parseBuildSha(response.headers.get(VAULT_BUILD_HEADER));
  if (!build || build === backendBuildSha) return;
  backendBuildSha = build;
  for (const listener of backendBuildListeners) {
    listener();
  }
}

export function getFrontendBuildSha(): string {
  return parseBuildSha(process.env.NEXT_PUBLIC_GIT_SHA) ?? DEV_BUILD_SHA;
}

export function getBackendBuildSha(): string | null {
  return backendBuildSha;
}

export function subscribeBackendBuildSha(listener: () => void): () => void {
  backendBuildListeners.add(listener);
  return () => {
    backendBuildListeners.delete(listener);
  };
}

export function formatShortBuildSha(sha: string): string {
  return sha === DEV_BUILD_SHA ? DEV_BUILD_SHA : sha.slice(0, SHORT_SHA_LENGTH);
}

export function buildCommitUrl(sha: string): string | null {
  return COMMIT_SHA_PATTERN.test(sha) ? `${REPO_COMMIT_BASE_URL}${sha}` : null;
}

export function formatErrorDiagnostics(error?: unknown): string {
  const parts = [`UI ${formatShortBuildSha(getFrontendBuildSha())}`];
  const apiBuild =
    error instanceof VaultError ? (error.build ?? getBackendBuildSha()) : getBackendBuildSha();
  if (apiBuild) parts.push(`API ${formatShortBuildSha(apiBuild)}`);
  const deploymentId = process.env.NEXT_PUBLIC_VERCEL_DEPLOYMENT_ID?.trim();
  if (deploymentId) parts.push(`Deploy ${deploymentId}`);
  if (error instanceof VaultError) {
    parts.push(`HTTP ${error.status}`);
    if (error.problemType && /^urn:media-library:[a-z-]+$/.test(error.problemType)) {
      parts.push(error.problemType.slice("urn:media-library:".length));
    }
  }
  if (error instanceof VaultError && error.requestId) {
    parts.push(`Req ${error.requestId}`);
  }
  return parts.join(" · ");
}

export class VaultError extends Error {
  readonly status: number;
  readonly retryAfterSeconds?: number;
  readonly problemType?: string;
  readonly requestId?: string;
  readonly build?: string;

  constructor(message: string, response: Response, problem?: ApiProblem) {
    super(message);
    this.name = "VaultError";
    this.status = response.status;
    const delay = Number(response.headers.get("Retry-After"));
    if (Number.isSafeInteger(delay) && delay > 0) this.retryAfterSeconds = delay;
    if (typeof problem?.type === "string") this.problemType = problem.type;
    const requestId = response.headers.get(REQUEST_ID_HEADER);
    const build = parseBuildSha(response.headers.get(VAULT_BUILD_HEADER));
    if (requestId && REQUEST_ID_PATTERN.test(requestId)) this.requestId = requestId;
    if (build) this.build = build;
  }
}

export type ErrorType<T = unknown> = T extends Error ? T : Error;

const MUTATING = new Set(["POST", "PUT", "PATCH", "DELETE"]);
let csrfPromise: Promise<CsrfHeaders> | null = null;

function resetCsrfToken() {
  csrfPromise = null;
}

async function getCsrfToken(): Promise<CsrfHeaders> {
  if (!csrfPromise) {
    csrfPromise = fetch("/api/auth/csrf", { credentials: "same-origin" })
      .then(async (response) => {
        recordBackendBuild(response);
        if (!response.ok) {
          throw new VaultError(`Could not obtain CSRF token (${response.status})`, response);
        }
        const data = (await parseBody(response)) as Partial<CsrfHeaders> | null;
        if (
          typeof data?.headerName !== "string" ||
          !data.headerName ||
          typeof data.token !== "string" ||
          !data.token
        ) {
          throw new VaultError("Backend returned an invalid CSRF token", response);
        }
        return { headerName: data.headerName, token: data.token };
      })
      .catch((error) => {
        csrfPromise = null;
        throw error;
      });
  }
  return csrfPromise;
}

async function parseBody(response: Response): Promise<unknown> {
  if (response.status === 204 || response.status === 205) return undefined;
  const mediaType = response.headers.get("content-type")?.split(";")[0]?.trim().toLowerCase();
  if (response.ok && mediaType === "image/svg+xml") return response.blob();
  if (mediaType === "application/json" || mediaType?.endsWith("+json")) {
    try {
      const body: unknown = await response.json();
      if (body !== null) return body;
    } catch (error) {
      if (!(error instanceof SyntaxError)) throw error;
    }
  }
  if (response.ok) throw new VaultError("Invalid response from Vault", response);
  return undefined;
}

export function throwForFailedResponse(response: Response, body?: unknown): never {
  const problem = typeof body === "object" && body !== null ? (body as ApiProblem) : undefined;
  const message =
    problem && typeof problem.detail === "string"
      ? problem.detail
      : problem && typeof problem.title === "string"
        ? problem.title
        : `Vault request failed (${response.status})`;
  throw new VaultError(message, response, problem);
}

/**
 * Orval custom fetch mutator: attaches same-origin session cookies, CSRF header on mutating
 * requests, one retry only when Spring rejects the CSRF token, and translates non-2xx into VaultError.
 */
export async function vaultFetchWithResponse<T>(
  url: string,
  options: RequestInit = {},
): Promise<{ data: T; response: Response }> {
  const method = (options.method ?? "GET").toUpperCase();
  const headers = new Headers(options.headers);
  if (MUTATING.has(method)) {
    const { headerName, token } = await getCsrfToken();
    headers.set(headerName, token);
  }

  let response = await fetch(url, {
    ...options,
    method,
    headers,
    credentials: "same-origin",
  });

  if (
    MUTATING.has(method) &&
    response.status === 403 &&
    response.headers.get(CSRF_INVALID_HEADER) === "1"
  ) {
    resetCsrfToken();
    try {
      const { headerName, token } = await getCsrfToken();
      const retryHeaders = new Headers(headers);
      retryHeaders.set(headerName, token);
      response = await fetch(url, {
        ...options,
        method,
        headers: retryHeaders,
        credentials: "same-origin",
      });
    } catch {
      // Fall through to report the original 403 response.
    }
  }

  recordBackendBuild(response);
  const body = await parseBody(response);
  if (!response.ok) {
    throwForFailedResponse(response, body);
  }
  return { data: body as T, response };
}

export async function vaultFetch<T>(url: string, options: RequestInit = {}): Promise<T> {
  const { data } = await vaultFetchWithResponse<T>(url, options);
  return data;
}

export async function logout(): Promise<void> {
  try {
    await vaultFetch<void>("/logout", { method: "POST" });
  } finally {
    resetCsrfToken();
  }
}
