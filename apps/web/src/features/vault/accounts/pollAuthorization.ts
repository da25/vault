import { getCompleteConnectionAuthorizationUrl } from "../../../lib/api/vault.ts";
import type { Completed, Pending } from "../../../lib/api/vault.schemas.ts";
import { VaultError, vaultFetchWithResponse } from "../../../lib/http.ts";

// Retry transport failures, throttling and a poll lease held by another request.
export function isTerminalPollError(error: unknown): error is VaultError {
  if (!(error instanceof VaultError)) return false;
  const { status, problemType } = error;
  if (status === 409 && problemType === "urn:media-library:connection-busy") return false;
  return status < 500 && status !== 408 && status !== 429;
}

export async function pollAuthorization(attempt: Pending, signal: AbortSignal) {
  const { data, response } = await vaultFetchWithResponse<Completed | Pending>(
    getCompleteConnectionAuthorizationUrl(attempt.id),
    { method: "POST", signal },
  );

  if (data?.id === attempt.id && data.provider === attempt.provider) {
    if (
      response.status === 200 &&
      data.status === "COMPLETED" &&
      typeof data.connectionId === "string" &&
      data.connectionId.trim()
    ) {
      return data;
    }
    if (response.status === 202 && data.status === "PENDING") {
      const retryAfterSeconds = Number(
        response.headers.get("Retry-After") ?? data.flow?.pollIntervalSeconds,
      );
      if (Number.isSafeInteger(retryAfterSeconds) && retryAfterSeconds > 0) {
        return { status: "PENDING" as const, retryAfterSeconds };
      }
    }
  }
  throw new VaultError("Invalid authorization response from Vault", response);
}
