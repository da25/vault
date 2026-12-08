import { queryOptions } from "@tanstack/react-query";
import { VaultError } from "@/lib/http";
import { fetchMediaEntries } from "@/lib/media-entries";
import {
  getCurrentUser,
  getGetCurrentUserQueryKey,
  getListMediaEntriesQueryKey,
} from "@/lib/api/vault";
import type {
  AppUser,
  Connection,
  ConnectionAuthorization,
  Media,
  MediaEntry,
  Provider,
  Sync,
} from "@/lib/api/vault.schemas";

export type { AppUser, Connection, ConnectionAuthorization, Media, MediaEntry, Provider, Sync };
export type MediaSort = "RECENT" | "TITLE";

export const PAGE_SIZE = 48;
export const LATEST_SYNCS_PARAMS = { limit: 20 } as const;

export function isSyncRunning(sync?: Sync | null): boolean {
  return sync?.status === "RUNNING";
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
    staleTime: 60_000,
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
    staleTime: 60_000,
    refetchOnWindowFocus: false,
  });
}
