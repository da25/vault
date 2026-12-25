import { keepPreviousData, useInfiniteQuery } from "@tanstack/react-query";
import { listWatchlist } from "../../../lib/api/vault.ts";
import type { ListWatchlistSort, WatchlistMedia } from "../../../lib/api/vault.schemas.ts";
import type { Media } from "./queries.ts";

export const WATCHLIST_PAGE_SIZE = 18;
const WATCHLIST_STALE_TIME_MS = 60_000;

export type WatchlistSort = ListWatchlistSort;
export type { WatchlistMedia };

export function watchlistQueryKey(params?: { sort?: WatchlistSort; search?: string }) {
  return ["watchlist", params?.sort ?? "RELEASED", params?.search ?? ""] as const;
}

export function useWatchlistInfinite(params: {
  sort: WatchlistSort;
  search: string;
  enabled: boolean;
}) {
  return useInfiniteQuery({
    queryKey: watchlistQueryKey({ sort: params.sort, search: params.search }),
    queryFn: ({ pageParam, signal }) =>
      listWatchlist(
        {
          sort: params.sort,
          search: params.search || undefined,
          cursor: pageParam,
          limit: WATCHLIST_PAGE_SIZE,
        },
        { signal },
      ),
    initialPageParam: undefined as string | undefined,
    getNextPageParam: (lastPage) => lastPage.nextCursor ?? undefined,
    enabled: params.enabled,
    placeholderData: keepPreviousData,
    staleTime: WATCHLIST_STALE_TIME_MS,
    refetchOnWindowFocus: false,
  });
}

export function watchlistToMedia(item: WatchlistMedia): Media {
  return {
    id: item.id,
    type: "movie",
    title: item.title,
    backdropUrl: item.backdropUrl ?? undefined,
    youtubeTrailerKey: item.youtubeTrailerKey ?? undefined,
    connectionIds: [],
  };
}
