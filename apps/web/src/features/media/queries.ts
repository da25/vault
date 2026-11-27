import { queryOptions } from "@tanstack/react-query";
import { api, unwrap } from "@/lib/client";
import type { components } from "@/lib/schema";

export type AppUser = components["schemas"]["AppUser"];
export type Media = components["schemas"]["MediaSummary"];
export type Connection = components["schemas"]["ConnectionSummary"];
export type Sync = components["schemas"]["SyncStatus"];
export type MediaSort = "RECENT" | "TITLE";

export const PAGE_SIZE = 48;
export const authKey = ["auth", "me"] as const;
export const connectionsKey = ["connections"] as const;
export const mediaKey = ["media"] as const;
export const syncKey = ["sync", "current"] as const;

export const isRunning = (sync?: Sync | null) => sync?.status === "RUNNING";

export function currentUserQuery() {
  return queryOptions({
    queryKey: authKey,
    queryFn: async ({ signal }): Promise<AppUser | null> => {
      const response = await api.GET("/api/me", { signal });
      if (response.response.status === 401 || response.response.status === 403) {
        return null;
      }
      return unwrap(response);
    },
    retry: false,
  });
}

export function connectionsQuery(enabled = true) {
  return queryOptions({
    queryKey: connectionsKey,
    queryFn: async ({ signal }) => unwrap(await api.GET("/api/connections", { signal })),
    enabled,
  });
}

export function currentSyncQuery() {
  return queryOptions({
    queryKey: syncKey,
    queryFn: async ({ signal }): Promise<Sync | null> => {
      const response = await api.GET("/api/sync/current", { signal });
      return response.response.status === 404 ? null : unwrap(response);
    },
    refetchInterval: (query) => (isRunning(query.state.data) ? 3000 : false),
  });
}

export function debridEntriesQuery(mediaId: string) {
  return queryOptions({
    queryKey: [...mediaKey, "entries", mediaId],
    queryFn: async ({ signal }) =>
      unwrap(
        await api.GET("/api/media/{id}/entries", {
          params: { path: { id: mediaId }, query: { limit: 100 } },
          signal,
        }),
      ).items,
    staleTime: 60_000,
  });
}
