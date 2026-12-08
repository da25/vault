import { infiniteQueryOptions, keepPreviousData, queryOptions } from "@tanstack/react-query";
import { fetchMediaEntries, VaultError } from "@/lib/client";
import {
  getCurrentUser,
  getSync,
  listConnections,
  listMedia,
  listProviders,
  listSyncs,
  type AppUser,
  type Connection,
  type ConnectionAuthorization,
  type Media,
  type MediaEntry,
  type Provider,
  type Sync,
} from "@/lib/generated-api";

export type { AppUser, Connection, ConnectionAuthorization, Media, MediaEntry, Provider, Sync };
export type MediaSort = "RECENT" | "TITLE";

export const PAGE_SIZE = 48;

export const queryKeys = {
  auth: ["auth", "me"] as const,
  providers: ["providers"] as const,
  connections: ["connections"] as const,
  sync: ["syncs", "latest"] as const,
  syncById: (id: string) => ["syncs", "by-id", id] as const,
  media: ["media"] as const,
  mediaList: (sort: MediaSort, search: string, connectionIds: readonly string[]) =>
    ["media", "list", sort, search, ...connectionIds] as const,
  mediaEntries: (mediaId: string, connectionIds: readonly string[]) =>
    ["media", "entries", mediaId, ...connectionIds] as const,
};

export function isSyncRunning(sync?: Sync | null): boolean {
  return sync?.status === "RUNNING";
}

export function currentUserQuery() {
  return queryOptions({
    queryKey: queryKeys.auth,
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

export function providersQuery(enabled: boolean) {
  return queryOptions({
    queryKey: queryKeys.providers,
    queryFn: async ({ signal }) => (await listProviders({ signal })).items,
    enabled,
    staleTime: 5 * 60_000,
  });
}

export function connectionsQuery(enabled: boolean) {
  return queryOptions({
    queryKey: queryKeys.connections,
    queryFn: async ({ signal }) => (await listConnections({ signal })).items,
    enabled,
    staleTime: 60_000,
  });
}

export function latestSyncsQuery() {
  return queryOptions({
    queryKey: queryKeys.sync,
    queryFn: async ({ signal }): Promise<Sync[]> => {
      const page = await listSyncs({ limit: 20 }, { signal });
      return page.items;
    },
    refetchOnWindowFocus: false,
  });
}

export function syncByIdQuery(id: string) {
  return queryOptions({
    queryKey: queryKeys.syncById(id),
    queryFn: async ({ signal }): Promise<Sync> => getSync(id, { signal }),
    refetchInterval: (query) => (isSyncRunning(query.state.data) ? 3_000 : false),
    refetchIntervalInBackground: false,
    refetchOnWindowFocus: true,
  });
}

export function mediaListQuery(sort: MediaSort, search: string, connectionIds: string[] = []) {
  return infiniteQueryOptions({
    queryKey: queryKeys.mediaList(sort, search, connectionIds),
    initialPageParam: undefined as string | undefined,
    queryFn: async ({ pageParam, signal }) =>
      listMedia(
        {
          type: "movie",
          sort,
          search,
          connectionId: connectionIds.length > 0 ? connectionIds : undefined,
          cursor: pageParam,
          limit: PAGE_SIZE,
        },
        { signal },
      ),
    getNextPageParam: (lastPage) => lastPage.nextCursor ?? undefined,
    placeholderData: keepPreviousData,
    staleTime: 60_000,
    refetchOnWindowFocus: false,
  });
}

export function mediaEntriesQuery(mediaId: string, connectionIds: string[] = []) {
  return queryOptions({
    queryKey: queryKeys.mediaEntries(mediaId, connectionIds),
    queryFn: ({ signal }) => fetchMediaEntries(mediaId, signal, connectionIds),
    staleTime: 60_000,
    refetchOnWindowFocus: false,
  });
}
