import createClient, { type Middleware } from "openapi-fetch";
import type { components, paths } from "./schema";

type CsrfState = { headerName: string; token: string };

const MUTATING = new Set(["POST", "PUT", "PATCH", "DELETE"]);
let csrfPromise: Promise<CsrfState> | null = null;

function resetCsrfToken() {
  csrfPromise = null;
}

async function getCsrfToken(): Promise<CsrfState> {
  if (!csrfPromise) {
    csrfPromise = fetch("/api/auth/csrf", { credentials: "same-origin" })
      .then(async (response) => {
        if (!response.ok) {
          throw new VaultError(`Could not obtain CSRF token (${response.status})`, response);
        }
        const data = await response.json() as Partial<CsrfState>;
        if (!data.headerName || !data.token) {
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

const csrfMiddleware: Middleware = {
  async onRequest({ request }) {
    if (!MUTATING.has(request.method.toUpperCase())) return request;
    const { headerName, token } = await getCsrfToken();
    request.headers.set(headerName, token);
    return request;
  },
  async onResponse({ request, response }) {
    if (
      MUTATING.has(request.method.toUpperCase()) &&
      response.status === 403 &&
      !request.headers.has("X-Vault-Csrf-Retry")
    ) {
      resetCsrfToken();
      try {
        const { headerName, token } = await getCsrfToken();
        const retryRequest = request.clone();
        retryRequest.headers.set(headerName, token);
        retryRequest.headers.set("X-Vault-Csrf-Retry", "1");
        return await fetch(retryRequest);
      } catch {
        return response;
      }
    }
    return response;
  },
};

export const api = createClient<paths>({
  baseUrl: "",
  credentials: "same-origin",
});
api.use(csrfMiddleware);

export async function fetchMediaEntries(
  mediaId: string,
  signal?: AbortSignal,
  connectionIds?: string[],
) {
  const entries: components["schemas"]["MediaEntry"][] = [];
  let cursor: string | undefined;
  do {
    const query: { limit: number; cursor?: string; connectionId?: string[] } = {
      limit: 100,
      cursor,
    };
    if (connectionIds && connectionIds.length > 0) {
      query.connectionId = connectionIds;
    }
    const page = unwrap(await api.GET("/api/media/{id}/entries", {
      params: { path: { id: mediaId }, query },
      signal,
    }));
    entries.push(...page.items);
    cursor = page.nextCursor ?? undefined;
  } while (cursor);
  return entries;
}

export async function logout(): Promise<void> {
  const { headerName, token } = await getCsrfToken();
  const response = await fetch("/logout", {
    method: "POST",
    credentials: "same-origin",
    headers: { [headerName]: token },
  });
  resetCsrfToken();
  requireSuccess({ response });
}

export class VaultError extends Error {
  readonly status: number;
  readonly problemType?: string;
  readonly activeSyncId?: string;
  readonly requestId?: string;
  readonly build?: string;

  constructor(message: string, response: Response, problem?: Record<string, unknown>) {
    super(message);
    this.name = "VaultError";
    this.status = response.status;
    if (typeof problem?.type === "string") this.problemType = problem.type;
    if (typeof problem?.activeSyncId === "string") this.activeSyncId = problem.activeSyncId;
    const requestId = response.headers.get("X-Request-ID");
    const build = response.headers.get("X-Vault-Build");
    if (requestId && /^[0-9a-f]{16}$/.test(requestId)) this.requestId = requestId;
    if (build && /^(dev|[0-9a-f]{7,64})$/.test(build)) this.build = build;
  }
}

export function requireSuccess({ response, error }: { response: Response; error?: unknown }) {
  if (response.ok) return;
  const problem =
    typeof error === "object" && error !== null ? (error as Record<string, unknown>) : undefined;
  const message = problem && typeof problem.detail === "string"
    ? problem.detail
    : problem && typeof problem.title === "string"
      ? problem.title
      : `Vault request failed (${response.status})`;
  throw new VaultError(message, response, problem);
}

export function unwrap<T>(result: { data?: T; error?: unknown; response: Response }): T {
  requireSuccess(result);
  if (result.data === undefined) throw new VaultError("Vault returned an empty response", result.response);
  return result.data;
}
