import createClient from "openapi-fetch";
import type { paths } from "./schema";

export const api = createClient<paths>({
  baseUrl: "",
  headers: { "X-Vault-Client": "local" },
});

export class VaultError extends Error {
  readonly status: number;
  readonly requestId?: string;
  readonly build?: string;

  constructor(message: string, response: Response) {
    super(message);
    this.name = "VaultError";
    this.status = response.status;
    const requestId = response.headers.get("X-Request-ID");
    const build = response.headers.get("X-Vault-Build");
    if (requestId && /^[0-9a-f]{16}$/.test(requestId)) this.requestId = requestId;
    if (build && /^(dev|[0-9a-f]{7,64})$/.test(build)) this.build = build;
  }
}

export function requireSuccess({ response, error }: { response: Response; error?: unknown }) {
  if (response.ok) return;
  const problem = typeof error === "object" && error !== null ? error : undefined;
  const message = problem && "detail" in problem && typeof problem.detail === "string"
    ? problem.detail
    : problem && "title" in problem && typeof problem.title === "string"
      ? problem.title
      : `Vault request failed (${response.status})`;
  throw new VaultError(message, response);
}

export function unwrap<T>(result: { data?: T; error?: unknown; response: Response }): T {
  requireSuccess(result);
  if (result.data === undefined) throw new VaultError("Vault returned an empty response", result.response);
  return result.data;
}
