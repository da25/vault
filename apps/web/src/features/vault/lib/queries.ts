import { infiniteQueryOptions, keepPreviousData, queryOptions } from "@tanstack/react-query";
import { api, fetchMediaEntries, unwrap } from "@/lib/client";
import type { components } from "@/lib/schema";

export type AppUser = components["schemas"]["AppUser"];
export type Provider = components["schemas"]["Provider"];
export type Connection = components["schemas"]["Connection"];
export type ConnectionAuthorization = components["schemas"]["ConnectionAuthorization"];
export type Media = components["schemas"]["Media"];
export type MediaEntry = components["schemas"]["MediaEntry"];
export type Sync = components["schemas"]["Sync"];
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

export function providersQuery(enabled: boolean) {
  return queryOptions({
    queryKey: queryKeys.providers,
    queryFn: async ({ signal }) => unwrap(await api.GET("/api/providers", { signal })).items,
    enabled,
    staleTime: 5 * 60_000,
  });
}

export function connectionsQuery(enabled: boolean) {
  return queryOptions({
    queryKey: queryKeys.connections,
    queryFn: async ({ signal }) => unwrap(await api.GET("/api/connections", { signal })).items,
    enabled,
    staleTime: 60_000,
  });
}

export function latestSyncsQuery() {
  return queryOptions({
    queryKey: queryKeys.sync,
    queryFn: async ({ signal }): Promise<Sync[]> => {
      const page = unwrap(await api.GET("/api/syncs", { params: { query: { limit: 20 } }, signal }));
      return page.items;
    },
    refetchOnWindowFocus: false,
  });
}

export function syncByIdQuery(id: string) {
  return queryOptions({
    queryKey: queryKeys.syncById(id),
    queryFn: async ({ signal }): Promise<Sync> =>
      unwrap(await api.GET("/api/syncs/{id}", { params: { path: { id } }, signal })),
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
      unwrap(
        await api.GET("/api/media", {
          params: {
            query: {
              type: "movie",
              sort,
              search,
              connectionId: connectionIds.length > 0 ? connectionIds : undefined,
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

export function mediaEntriesQuery(mediaId: string, connectionIds: string[] = []) {
  return queryOptions({
    queryKey: queryKeys.mediaEntries(mediaId, connectionIds),
    queryFn: ({ signal }) => fetchMediaEntries(mediaId, signal, connectionIds),
    staleTime: 60_000,
    refetchOnWindowFocus: false,
  });
}
