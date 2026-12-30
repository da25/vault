import assert from "node:assert/strict";
import test from "node:test";
import { QueryClient, QueryObserver } from "@tanstack/react-query";
import {
  getGetMediaQueryKey,
  getGetMediaEnrichmentQueryKey,
  getListLibraryMoviesInfiniteQueryKey,
  getGetSyncQueryKey,
  getListSyncsQueryKey,
} from "../src/lib/api/vault.ts";
import { libraryCopiesKey, LATEST_SYNCS_PARAMS } from "../src/features/vault/lib/queries.ts";
import {
  offersLibraryUpdate,
  reconcileSync,
  recordSyncs,
  mergeSyncs,
} from "../src/features/vault/lib/syncCompletion.ts";
import { watchlistQueryKey } from "../src/features/vault/lib/watchlist.ts";

for (const { label, sync, size, wait } of [
  {
    label: "returning copy",
    sync: { status: "COMPLETED", result: { identified: 0, removed: 0 } },
    size: 1,
    wait: false,
  },
  { label: "cancelled after publication", sync: { status: "CANCELED" }, size: 1, wait: false },
  { label: "failed after publication", sync: { status: "FAILED" }, size: 1, wait: false },
  {
    label: "first import",
    sync: { status: "COMPLETED", result: { identified: 1 } },
    size: 0,
    wait: false,
  },
  {
    label: "removal on populated shelf",
    sync: { status: "COMPLETED", result: { removed: 3 } },
    size: 4,
    wait: true,
  },
]) {
  test(`sync completion reconciles ${label}`, async () => {
    const client = new QueryClient();
    const key = getListLibraryMoviesInfiniteQueryKey({ search: "Arrival" });
    const copies = [...libraryCopiesKey, "movie"];
    const watch = watchlistQueryKey({ search: "Arrival" });
    const detail = getGetMediaQueryKey("movie");
    const enrichment = getGetMediaEnrichmentQueryKey("movie");
    for (const k of [key, copies, watch, detail, enrichment]) client.setQueryData(k, "before");
    const observer = new QueryObserver(client, {
      queryKey: key,
      staleTime: Infinity,
      queryFn: async () => "after",
    });
    const unsubscribe = observer.subscribe(() => {});
    try {
      const defer = offersLibraryUpdate([sync], size);
      assert.equal(defer, wait);
      await reconcileSync(client, defer);
      assert.equal(client.getQueryState(detail).isInvalidated, true);
      assert.equal(client.getQueryState(enrichment).isInvalidated, false);
      assert.equal(client.getQueryState(copies).isInvalidated, true);
      assert.equal(client.getQueryState(watch).isInvalidated, true);
      assert.equal(client.getQueryData(key), wait ? "before" : "after");
      assert.equal(client.getQueryState(key).isInvalidated, wait);
    } finally {
      unsubscribe();
      client.clear();
    }
  });
}

test("a late read from before publication cannot replace the refreshed shelf", async () => {
  const client = new QueryClient();
  const key = getListLibraryMoviesInfiniteQueryKey();
  const pending = Promise.withResolvers();
  let calls = 0;
  const observer = new QueryObserver(client, {
    queryKey: key,
    queryFn: () => (++calls === 1 ? pending.promise : Promise.resolve("published")),
  });
  const unsubscribe = observer.subscribe(() => {});
  try {
    await reconcileSync(client, false);
    pending.resolve("old");
    await pending.promise;
    assert.equal(calls, 2);
    assert.equal(client.getQueryData(key), "published");
  } finally {
    unsubscribe();
    client.clear();
  }
});

test("linking another account retains active syncs and late start receipts cannot reopen a run", () => {
  const client = new QueryClient();
  const key = getListSyncsQueryKey(LATEST_SYNCS_PARAMS);
  const first = {
    id: "a",
    connectionId: "1",
    status: "RUNNING",
    startedAt: "2026-06-01T00:00:00Z",
  };
  const second = { ...first, id: "b", connectionId: "2", startedAt: "2026-06-02T00:00:00Z" };
  const done = { ...first, status: "COMPLETED", result: { identified: 2 } };
  client.setQueryData(key, { items: [first], nextCursor: "older" });
  recordSyncs(client, [second]);
  assert.deepEqual(client.getQueryData(key).items, [second, first]);
  recordSyncs(client, [done]);
  recordSyncs(client, [first]);
  assert.deepEqual(client.getQueryData(key), { items: [second, done], nextCursor: "older" });
  assert.deepEqual(client.getQueryData(getGetSyncQueryKey("a", { connectionId: "1" })), done);
  assert.deepEqual(mergeSyncs([done], [first]), [done]);
  client.clear();
});
