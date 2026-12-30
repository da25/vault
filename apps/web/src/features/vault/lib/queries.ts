import { queryOptions, type QueryClient, type QueryFilters } from "@tanstack/react-query";
import { getCurrentUser, getGetCurrentUserQueryKey } from "../../../lib/api/vault.ts";
import type {
  AppUser,
  Connection,
  ListLibraryMoviesWatched,
  LibraryMovie,
  Provider,
  Sync,
} from "../../../lib/api/vault.schemas.ts";
import { VaultError } from "../../../lib/http.ts";

export type { AppUser, Connection, LibraryMovie, Provider, Sync };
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

const QUERY_STALE_TIME_MS = 60_000;

export function isSyncActive(sync?: Sync | null): boolean {
  return sync?.status === "RUNNING" || sync?.status === "PAUSED";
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
