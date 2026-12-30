import { queryOptions, type QueryClient, type QueryFilters } from "@tanstack/react-query";
import {
  getCurrentUser,
  getGetCurrentUserQueryKey,
  listLibraryCopies,
} from "../../../lib/api/vault.ts";
import type {
  AppUser,
  Connection,
  ListLibraryCopiesParams,
  ListLibraryMoviesWatched,
  LibraryMovie,
  LibraryCopy,
  Provider,
  Sync,
} from "../../../lib/api/vault.schemas.ts";
import { VaultError } from "../../../lib/http.ts";

export type { AppUser, Connection, LibraryMovie, LibraryCopy, Provider, Sync };
export type { ListLibraryMoviesSort as LibrarySort } from "../../../lib/api/vault.schemas.ts";

export function effectiveWatchFilter(requested: ListLibraryMoviesWatched, hasWatchlist: boolean) {
  return hasWatchlist ? requested : "ALL";
}

export type LibraryWatchedFilter = ListLibraryMoviesWatched;

export type MoviePresentation = Pick<
  LibraryMovie,
  | "id"
  | "title"
  | "logoUrl"
  | "backdropUrl"
  | "youtubeTrailerKey"
  | "releasedDate"
  | "runtimeMinutes"
  | "genres"
> & { watched?: boolean; watchStatus: LibraryMovie["watchStatus"] };

export const PAGE_SIZE = 48;
export const LATEST_SYNCS_PARAMS = { limit: 20 } as const;

const LIBRARY_COPIES_PAGE_LIMIT = 100;
const QUERY_STALE_TIME_MS = 60_000;

export function isSyncActive(sync?: Sync | null): boolean {
  return sync?.status === "RUNNING" || sync?.status === "PAUSED";
}

export async function fetchLibraryCopies(
  movieId: string,
  signal?: AbortSignal,
  connectionIds?: string[],
): Promise<LibraryCopy[]> {
  const copies: LibraryCopy[] = [];
  let cursor: string | undefined;
  do {
    const params: ListLibraryCopiesParams = {
      limit: LIBRARY_COPIES_PAGE_LIMIT,
      cursor,
    };
    if (connectionIds && connectionIds.length > 0) {
      params.connectionId = connectionIds;
    }
    const page = await listLibraryCopies(movieId, params, { signal });
    copies.push(...page.items);
    cursor = page.nextCursor ?? undefined;
  } while (cursor);
  return copies;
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

// Movie details include the owner's copies and watch status. Enrichment is independent.
export const movieDetails = {
  predicate: ({ queryKey: [url] }) => typeof url === "string" && /^\/api\/media\/[^/]+$/.test(url),
} satisfies QueryFilters;

export async function refreshMovieDetails(client: QueryClient) {
  await client.cancelQueries(movieDetails);
  await client.invalidateQueries(movieDetails);
}

export const libraryCopiesKey = ["library-copies"] as const;

export function libraryCopiesQuery(movieId: string, connectionIds: string[] = []) {
  return queryOptions({
    queryKey: [...libraryCopiesKey, movieId, connectionIds],
    queryFn: ({ signal }) => fetchLibraryCopies(movieId, signal, connectionIds),
    staleTime: QUERY_STALE_TIME_MS,
    refetchOnWindowFocus: false,
  });
}
