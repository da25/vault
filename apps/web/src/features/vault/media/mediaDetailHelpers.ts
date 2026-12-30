import type { QueryClient } from "@tanstack/react-query";
import { getListMediaInfiniteQueryKey } from "@/lib/api/vault";
import type { Media, MediaDetail, WatchlistMedia } from "@/lib/api/vault.schemas";

export function formatRuntime(minutes: number): string {
  const hrs = Math.floor(minutes / 60);
  const mins = minutes % 60;
  if (hrs === 0) return `${mins}m`;
  if (mins === 0) return `${hrs}h`;
  return `${hrs}h ${mins}m`;
}

/**
 * Seeds `/media/[id]` immediately from already-cached library or watchlist infinite queries
 * so the hero renders on frame 1 without waiting for `GET /api/media/{id}`.
 */
export function findCachedMediaSeed(client: QueryClient, mediaId: string): MediaDetail | undefined {
  const libraryQueries = client.getQueriesData<{ pages?: Array<{ items?: Media[] }> }>({
    queryKey: getListMediaInfiniteQueryKey(),
  });
  for (const [, data] of libraryQueries) {
    for (const page of data?.pages ?? []) {
      const hit = page.items?.find((item) => item.id === mediaId);
      if (hit) {
        return {
          id: hit.id,
          type: hit.type,
          title: hit.title,
          backdropUrl: hit.backdropUrl,
          logoUrl: hit.logoUrl,
          youtubeTrailerKey: hit.youtubeTrailerKey,
          watchStatus: hit.watchStatus,
          watched: hit.watched,
          releasedDate: hit.releasedDate,
          runtimeMinutes: hit.runtimeMinutes,
          genres: hit.genres,
          entries: [],
          externalIds: {},
        };
      }
    }
  }

  const watchlistQueries = client.getQueriesData<{ pages?: Array<{ items?: WatchlistMedia[] }> }>({
    queryKey: ["watchlist"],
  });
  for (const [, data] of watchlistQueries) {
    for (const page of data?.pages ?? []) {
      const hit = page.items?.find((item) => item.mediaId === mediaId);
      if (hit) {
        return {
          id: hit.mediaId,
          type: "movie",
          title: hit.title,
          backdropUrl: hit.backdropUrl,
          logoUrl: hit.logoUrl,
          youtubeTrailerKey: hit.youtubeTrailerKey,
          watchStatus: "PLAN_TO_WATCH",
          watched: false,
          releasedDate: hit.releasedDate,
          runtimeMinutes: hit.runtimeMinutes,
          genres: hit.genres,
          entries: [],
          externalIds: {},
        };
      }
    }
  }

  return undefined;
}
