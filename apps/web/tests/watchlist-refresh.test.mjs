import assert from "node:assert/strict";
import test from "node:test";
import { QueryClient, QueryObserver } from "@tanstack/react-query";
import {
  reconcileWatchlist,
  reloadWatchlist,
  watchlistQueryKey,
  watchlistRefreshMessage,
} from "../src/features/vault/lib/watchlist.ts";
import { VaultError } from "../src/lib/http.ts";
import { getRefreshWatchlistUrl } from "../src/lib/api/vault.ts";

test("a late first read cannot replace the first successful import", async () => {
  const client = new QueryClient();
  const key = watchlistQueryKey();
  const pending = Promise.withResolvers();
  let calls = 0;
  const observer = new QueryObserver(client, {
    queryKey: key,
    queryFn: () => (++calls === 1 ? pending.promise : Promise.resolve(["Arrival"])),
  });
  const unsubscribe = observer.subscribe(() => {});
  try {
    await reloadWatchlist(client);
    pending.resolve([]);
    await pending.promise;
    assert.equal(calls, 2);
    assert.deepEqual(client.getQueryData(key), ["Arrival"]);
  } finally {
    unsubscribe();
    client.clear();
  }
});

test("automatic and manual checks use the same endpoint with explicit freshness policy", () => {
  assert.equal(getRefreshWatchlistUrl({ force: false }), "/api/watchlist/refresh?force=false");
  assert.equal(getRefreshWatchlistUrl({ force: true }), "/api/watchlist/refresh?force=true");
});

test("fresh checks preserve matching pages and invalidate older snapshots after a background import", async () => {
  const client = new QueryClient();
  const current = watchlistQueryKey();
  const old = watchlistQueryKey({ sort: "TITLE" });
  const page = { state: "READY", items: [{ id: "abc" }], revision: "v2" };
  client.setQueryData(current, { pages: [page] });
  client.setQueryData(old, { pages: [{ ...page, revision: "v1" }] });
  await reconcileWatchlist(client, { revision: "v2", lastCheckedAt: "now" });
  assert.equal(client.getQueryState(current).isInvalidated, false);
  assert.deepEqual(client.getQueryData(current).pages, [{ ...page, lastCheckedAt: "now" }]);
  assert.equal(client.getQueryState(old).isInvalidated, true);
  client.clear();
});

test("refresh errors distinguish cooldowns from outages without exposing upstream details", () => {
  const limited = new VaultError(
    "private",
    new Response(null, { status: 429, headers: { "Retry-After": "120" } }),
  );
  const outage = new VaultError("private", new Response(null, { status: 502 }), {
    type: "urn:media-library:provider-unavailable",
  });
  assert.match(watchlistRefreshMessage(limited), /2 min/);
  assert.equal(watchlistRefreshMessage(outage), "Simkl is temporarily unavailable.");
  assert.doesNotMatch(watchlistRefreshMessage(new Error("private")), /private/);
});
