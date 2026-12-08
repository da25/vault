import {
  listMediaEntries,
  type ListMediaEntriesParams,
  type MediaEntry,
} from "./generated-api.ts";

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
