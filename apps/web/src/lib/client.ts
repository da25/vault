import {
  getCompleteConnectionAuthorizationUrl,
  listMediaEntries,
  type ConnectionAuthorization,
  type ListMediaEntriesParams,
  type MediaEntry,
} from "./generated-api.ts";
import {
  getCsrfToken,
  requireSuccess,
  resetCsrfToken,
  unwrap,
  VaultError,
  vaultFetchWithResponse,
} from "./mutator.ts";

export { requireSuccess, unwrap, VaultError };

export async function fetchMediaEntries(
  mediaId: string,
  signal?: AbortSignal,
  connectionIds?: string[],
): Promise<MediaEntry[]> {
  const entries: MediaEntry[] = [];
  let cursor: string | undefined;
  do {
    const params: ListMediaEntriesParams = {
      limit: 100,
      cursor,
    };
    if (connectionIds && connectionIds.length > 0) {
      params.connectionId = connectionIds;
    }
    const page = await listMediaEntries(mediaId, params, { signal });
    entries.push(...page.items);
    cursor = page.nextCursor ?? undefined;
  } while (cursor);
  return entries;
}

export async function completeConnectionAuthorizationWithMeta(
  id: string,
  options?: RequestInit,
): Promise<{ data: ConnectionAuthorization; response: Response }> {
  return vaultFetchWithResponse<ConnectionAuthorization>(
    getCompleteConnectionAuthorizationUrl(id),
    {
      ...options,
      method: "POST",
    },
  );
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
