import { listMediaEntries } from "./api/vault.ts";
import type { ListMediaEntriesParams, MediaEntry } from "./api/vault.schemas.ts";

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
