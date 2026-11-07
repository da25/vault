import { queryOptions } from "@tanstack/react-query";
import { api, unwrap } from "@/lib/client";
import type { components } from "@/lib/schema";

export type Media = components["schemas"]["MediaSummary"];
export type Connection = components["schemas"]["ConnectionRead"];
export type Sync = components["schemas"]["SyncStatus"];
export type MediaSort = "recent" | "title";
export const PAGE_SIZE = 48;
export const mediaKey = ["media"] as const;
export const syncKey = ["sync", "current"] as const;
export const isRunning = (sync?: Sync | null) =>
  sync?.execution_status === "RUNNING" || sync?.execution_status === "CONTINUED_AS_NEW";

export function currentSyncQuery() {
  return queryOptions({
    queryKey: syncKey,
    queryFn: async ({ signal }): Promise<Sync | null> => {
      const response = await api.GET("/api/sync/current", { signal });
      return response.response.status === 404 ? null : unwrap(response);
    },
    refetchInterval: (query) => isRunning(query.state.data) ? 1200 : false,
  });
}

export function debridEntriesQuery(mediaId: string) {
  return queryOptions({
    queryKey: [...mediaKey, "entries", mediaId],
    queryFn: async ({ signal }) => unwrap(await api.GET("/api/media/{media_id}/entries", {
      params: { path: { media_id: mediaId } }, signal,
    })),
  });
}
