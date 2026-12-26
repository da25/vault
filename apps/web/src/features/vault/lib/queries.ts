import { queryOptions } from "@tanstack/react-query";
import {
  getCurrentUser,
  getGetCurrentUserQueryKey,
  getListMediaEntriesQueryKey,
  listMediaEntries,
} from "../../../lib/api/vault.ts";
import type {
  AppUser,
  Connection,
  ConnectionAuthorization,
  ListMediaEntriesParams,
  Media,
  MediaEntry,
  Provider,
  Sync,
} from "../../../lib/api/vault.schemas.ts";
import { VaultError } from "../../../lib/http.ts";

export type { AppUser, Connection, ConnectionAuthorization, Media, MediaEntry, Provider, Sync };
export type MediaSort = "RECENT" | "TITLE";
export type MediaWatchedFilter = "ALL" | "UNWATCHED" | "WATCHED";

export const PAGE_SIZE = 48;
export const LATEST_SYNCS_PARAMS = { limit: 20 } as const;

const MEDIA_ENTRIES_PAGE_LIMIT = 100;
const QUERY_STALE_TIME_MS = 60_000;

export function isSyncRunning(sync?: Sync | null): boolean {
  return sync?.status === "RUNNING";
}

export async function fetchMediaEntries(
  mediaId: string,
  signal?: AbortSignal,
  connectionIds?: string[],
): Promise<MediaEntry[]> {
  const entries: MediaEntry[] = [];
  let cursor: string | undefined;
  do {
    const params: ListMediaEntriesParams = {
      limit: MEDIA_ENTRIES_PAGE_LIMIT,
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

export function currentUserQuery() {
  return queryOptions({
    queryKey: getGetCurrentUserQueryKey(),
    queryFn: async ({ signal }): Promise<AppUser | null> => {
      try {
        return await getCurrentUser({ signal });
      } catch (error) {
        if (error instanceof VaultError && (error.status === 401 || error.status === 403)) {
          return null;
        }
        throw error;
      }
    },
    staleTime: QUERY_STALE_TIME_MS,
    retry: false,
  });
}

export function mediaEntriesQuery(mediaId: string, connectionIds: string[] = []) {
  return queryOptions({
    queryKey: getListMediaEntriesQueryKey(
      mediaId,
      connectionIds.length > 0 ? { connectionId: connectionIds } : undefined,
    ),
    queryFn: ({ signal }) => fetchMediaEntries(mediaId, signal, connectionIds),
    staleTime: QUERY_STALE_TIME_MS,
    refetchOnWindowFocus: false,
  });
}
