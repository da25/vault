import { infiniteQueryOptions, keepPreviousData, queryOptions } from "@tanstack/react-query";
import { api, unwrap } from "@/lib/client";
import type { components } from "@/lib/schema";

export type AppUser = components["schemas"]["AppUser"];
export type Connection = components["schemas"]["ConnectionSummary"];
export type DeviceAuthorization = components["schemas"]["DeviceAuthorization"];
export type Media = components["schemas"]["MediaSummary"];
export type MediaEntry = components["schemas"]["EntrySummary"];
export type Sync = components["schemas"]["SyncStatus"];
export type MediaSort = "RECENT" | "TITLE";

export const PAGE_SIZE = 48;

export const queryKeys = {
  auth: ["auth", "me"] as const,
  connections: ["connections"] as const,
  sync: ["sync", "current"] as const,
  media: ["media"] as const,
  mediaList: (sort: MediaSort, search: string) => ["media", "list", sort, search] as const,
  mediaEntries: (mediaId: string) => ["media", "entries", mediaId] as const,
};

export function isSyncRunning(sync?: Sync | null): boolean {
  return sync?.status === "RUNNING";
}

export function currentUserQuery() {
  return queryOptions({
    queryKey: queryKeys.auth,
    queryFn: async ({ signal }): Promise<AppUser | null> => {
      const response = await api.GET("/api/me", { signal });
      if (response.response.status === 401 || response.response.status === 403) {
        return null;
      }
      return unwrap(response);
    },
    staleTime: 60_000,
    retry: false,
  });
}

export function connectionsQuery(enabled: boolean) {
  return queryOptions({
    queryKey: queryKeys.connections,
    queryFn: async ({ signal }) => unwrap(await api.GET("/api/connections", { signal })),
    enabled,
    staleTime: 60_000,
  });
}

export function currentSyncQuery() {
  return queryOptions({
    queryKey: queryKeys.sync,
    queryFn: async ({ signal }): Promise<Sync | null> => {
      const response = await api.GET("/api/sync/current", { signal });
      return response.response.status === 404 ? null : unwrap(response);
    },
    refetchInterval: (query) => (isSyncRunning(query.state.data) ? 3_000 : false),
    refetchOnWindowFocus: false,
  });
}

export function mediaListQuery(sort: MediaSort, search: string) {
  return infiniteQueryOptions({
    queryKey: queryKeys.mediaList(sort, search),
    initialPageParam: undefined as string | undefined,
    queryFn: async ({ pageParam, signal }) =>
      unwrap(
        await api.GET("/api/media", {
          params: {
            query: {
              type: "movie",
              sort,
              search,
              cursor: pageParam,
              limit: PAGE_SIZE,
            },
          },
          signal,
        }),
      ),
    getNextPageParam: (lastPage) => lastPage.nextCursor ?? undefined,
    placeholderData: keepPreviousData,
    staleTime: 60_000,
    refetchOnWindowFocus: false,
  });
}

export function mediaEntriesQuery(mediaId: string) {
  return queryOptions({
    queryKey: queryKeys.mediaEntries(mediaId),
    queryFn: async ({ signal }) =>
      unwrap(
        await api.GET("/api/media/{id}/entries", {
          params: { path: { id: mediaId }, query: { limit: 100 } },
          signal,
        }),
      ).items,
    staleTime: 60_000,
    refetchOnWindowFocus: false,
  });
}
