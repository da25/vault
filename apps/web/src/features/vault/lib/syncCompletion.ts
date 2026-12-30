import type { QueryClient } from "@tanstack/react-query";
import {
  getGetSyncQueryKey,
  getListSyncsQueryKey,
  getListConnectionsQueryKey,
  getListLibraryMoviesInfiniteQueryKey,
} from "../../../lib/api/vault.ts";
import type { CursorPageSync } from "../../../lib/api/vault.schemas.ts";
import {
  refreshMovieDetails,
  isSyncActive,
  LATEST_SYNCS_PARAMS,
  libraryCopiesKey,
  type Sync,
} from "./queries.ts";

// A run cannot become active again after it finishes. History can lag the direct lookup.
export function mergeSyncs(incoming: readonly Sync[], existing: readonly Sync[] = []): Sync[] {
  const byId = new Map(existing.map((sync) => [sync.id, sync]));
  for (const sync of incoming) {
    const previous = byId.get(sync.id);
    if (!previous || isSyncActive(previous) || !isSyncActive(sync)) byId.set(sync.id, sync);
  }
  return [...byId.values()].sort((a, b) => Date.parse(b.startedAt) - Date.parse(a.startedAt));
}

export function recordSyncs(client: QueryClient, runs: readonly Sync[]) {
  client.setQueryData<CursorPageSync>(getListSyncsQueryKey(LATEST_SYNCS_PARAMS), (page) => ({
    nextCursor: page?.nextCursor ?? null,
    items: mergeSyncs(runs, page?.items),
  }));
  for (const run of runs) {
    client.setQueryData<Sync>(
      getGetSyncQueryKey(run.id, { connectionId: run.connectionId }),
      (previous) => (previous && !isSyncActive(previous) ? previous : run),
    );
  }
}

export function offersLibraryUpdate(finished: readonly Sync[], shelfSize: number) {
  return (
    shelfSize > 0 &&
    finished.some(({ result }) => result && (result.identified > 0 || result.removed > 0))
  );
}

// Returning copies and partial commits can change membership without changing either counter.
export async function reconcileSync(client: QueryClient, waitForPull: boolean) {
  async function refresh(queryKey: readonly unknown[], defer = false) {
    await client.cancelQueries({ queryKey });
    await client.invalidateQueries({ queryKey, refetchType: defer ? "none" : "active" });
  }

  await Promise.all([
    refresh(getListLibraryMoviesInfiniteQueryKey(), waitForPull),
    refresh(libraryCopiesKey),
    refreshMovieDetails(client),
    refresh(["watchlist"]),
    refresh(getListConnectionsQueryKey()),
  ]);
}
