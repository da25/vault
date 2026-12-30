import {
  keepPreviousData,
  useInfiniteQuery,
  useQuery,
  useQueryClient,
  type InfiniteData,
  type QueryClient,
} from "@tanstack/react-query";
import { VaultError } from "../../../lib/http.ts";
import { listWatchlist, enrichWatchlist } from "../../../lib/api/vault.ts";
import type {
  ListWatchlistSort,
  WatchlistMovie,
  WatchlistPage,
  WatchlistRefresh,
} from "../../../lib/api/vault.schemas.ts";

export function watchlistRefreshMessage(error: unknown): string {
  if (error instanceof VaultError) {
    if (error.status === 429) {
      const delay = error.retryAfterSeconds;
      if (!delay) return "Simkl is limiting requests. Please try again later.";
      const minutes = Math.ceil(delay / 60);
      const wait = delay < 60 ? `${delay}s` : `${minutes} min`;
      return `Simkl requested a ${wait} pause after the last refresh attempt.`;
    }
    if (error.problemType === "urn:media-library:provider-unavailable") {
      return "Simkl is temporarily unavailable.";
    }
    if (error.status === 401) return "Sign in again to refresh your watchlist.";
  }
  return "Couldn’t refresh your watchlist.";
}

export const WATCHLIST_PAGE_SIZE = 36;
const WATCHLIST_STALE_TIME_MS = 60_000;

export type WatchlistSort = ListWatchlistSort;
export type { WatchlistMovie };

export function watchlistQueryKey(params?: { sort?: WatchlistSort; search?: string }) {
  return ["watchlist", params?.sort ?? "RELEASED", params?.search ?? ""] as const;
}

export function watchlistInfiniteQueryOptions(params: { sort: WatchlistSort; search: string }) {
  return {
    queryKey: watchlistQueryKey({ sort: params.sort, search: params.search }),
    queryFn: ({ pageParam, signal }: { pageParam: string | undefined; signal?: AbortSignal }) =>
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
    getNextPageParam: (lastPage: Awaited<ReturnType<typeof listWatchlist>>) =>
      lastPage.nextCursor ?? undefined,
    staleTime: WATCHLIST_STALE_TIME_MS,
  };
}

export function useWatchlistInfinite(params: {
  sort: WatchlistSort;
  search: string;
  enabled: boolean;
}) {
  return useInfiniteQuery({
    ...watchlistInfiniteQueryOptions({ sort: params.sort, search: params.search }),
    enabled: params.enabled,
    placeholderData: keepPreviousData,
    refetchOnWindowFocus: false,
  });
}

// An initial read can still be in flight when a fast refresh finishes. Do not
// reuse its pre-sync response when refetching the newly committed snapshot.
export async function reloadWatchlist(client: QueryClient) {
  const filter = { queryKey: ["watchlist"] };
  await client.cancelQueries(filter);
  await client.invalidateQueries(filter);
}

// A login refresh can publish before the route's own freshness check runs.
export async function reconcileWatchlist(client: QueryClient, snapshot: WatchlistRefresh) {
  const cached = client.getQueriesData<InfiniteData<WatchlistPage>>({ queryKey: ["watchlist"] });
  await Promise.all(
    cached.map(async ([queryKey, data]) => {
      if (
        !data ||
        data.pages.some(
          (page) =>
            page.state === "RECONNECT_REQUIRED" ||
            page.state === "DISCONNECTED" ||
            (page.revision ?? null) !== (snapshot.revision ?? null),
        )
      ) {
        const target = { queryKey, exact: true };
        await client.cancelQueries(target);
        await client.invalidateQueries(target);
        return;
      }
      client.setQueryData(
        queryKey,
        {
          ...data,
          pages: data.pages.map((page) => ({ ...page, lastCheckedAt: snapshot.lastCheckedAt })),
        },
        { updatedAt: client.getQueryState(queryKey)?.dataUpdatedAt },
      );
    }),
  );
}

const DETAIL_BATCH_SIZE = 36;

export function useWatchlistDetails(
  accountId: string | undefined,
  movies: WatchlistMovie[],
  enabled: boolean,
) {
  const client = useQueryClient();
  const missing = movies.filter((movie) => movie.needsDetails).map((movie) => movie.id);
  useQuery({
    queryKey: ["watchlist-details", accountId, missing],
    enabled: Boolean(accountId) && missing.length > 0 && enabled,
    staleTime: 5 * 60_000,
    retry: false,
    queryFn: async ({ signal }) => {
      let updated = 0;
      try {
        for (let start = 0; start < missing.length; start += DETAIL_BATCH_SIZE) {
          const ids = missing.slice(start, start + DETAIL_BATCH_SIZE);
          updated += await enrichWatchlist({ ids }, { signal });
        }
        return updated;
      } finally {
        if (updated > 0) void reloadWatchlist(client);
      }
    },
  });
}
