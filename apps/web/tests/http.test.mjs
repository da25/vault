import assert from "node:assert/strict";
import test from "node:test";
import { NextRequest } from "next/server.js";
import {
  buildCommitUrl,
  formatErrorDiagnostics,
  formatShortBuildSha,
  getBackendBuildSha,
  subscribeBackendBuildSha,
  throwForFailedResponse,
  VaultError,
  vaultFetch,
} from "../src/lib/http.ts";
import { fetchMediaEntries } from "../src/features/vault/lib/queries.ts";
import { proxy } from "../src/proxy.ts";

test("available copies follow every cursor in server order and forward the cancellation signal", async (t) => {
  const signal = new AbortController().signal;
  const copies = Array.from({ length: 205 }, (_, i) => ({
    id: String(i),
    name: `Copy ${i}`,
    sizeBytes: 205 - i,
    videoResolution: null,
  }));
  const cursors = [undefined, "second-page", "third-page"];
  let requests = 0;
  t.mock.method(globalThis, "fetch", async (input, init) => {
    const url = new URL(String(input), "http://localhost");
    assert.equal(url.pathname, "/api/media/movie-id/entries");
    assert.equal(url.searchParams.get("limit"), "100");
    assert.equal(url.searchParams.get("cursor") ?? undefined, cursors[requests]);
    assert.equal(init?.signal, signal);
    assert.equal(init?.credentials, "same-origin");
    const items = copies.slice(requests * 100, (requests + 1) * 100);
    requests += 1;
    return Response.json({ items, nextCursor: cursors[requests] ?? null });
  });

  assert.deepEqual(await fetchMediaEntries("movie-id", signal), copies);
  assert.equal(requests, 3);
});

test("a failed later copy page rejects instead of returning a truncated success", async (t) => {
  let requests = 0;
  t.mock.method(globalThis, "fetch", async () => {
    if (requests++ === 0) {
      return Response.json({ items: [{ id: "first-copy" }], nextCursor: "more" });
    }
    return Response.json({ detail: "Try again" }, { status: 503 });
  });

  await assert.rejects(
    fetchMediaEntries("movie-id"),
    (error) => error instanceof VaultError && error.status === 503,
  );
  assert.equal(requests, 2);
});

test("API failures preserve validated support metadata", () => {
  const response = new Response(null, {
    status: 503,
    headers: { "X-Request-ID": "0123456789abcdef", "X-Vault-Build": "1234567" },
  });
  assert.throws(
    () =>
      throwForFailedResponse(response, {
        type: "temporal_unavailable",
        title: "Service Unavailable",
        detail: "Try again",
        status: 503,
      }),
    (error) =>
      error instanceof VaultError &&
      error.message === "Try again" &&
      error.status === 503 &&
      error.requestId === "0123456789abcdef" &&
      error.build === "1234567",
  );
});

test("malformed diagnostic metadata falls back to the HTTP status", () => {
  const response = new Response(null, {
    status: 502,
    headers: { "X-Request-ID": "invalid request id", "X-Vault-Build": "not a revision" },
  });
  assert.throws(
    () => throwForFailedResponse(response, "Bad gateway"),
    (error) =>
      error instanceof VaultError &&
      error.message === "Vault request failed (502)" &&
      error.requestId === undefined &&
      error.build === undefined,
  );
});

test("the API proxy accepts loopback and rejects remote and missing Host headers", () => {
  for (const [host, expected] of [
    ["localhost:3000", 200],
    ["127.0.0.1", 200],
    ["localhost.evil.test", 403],
    ["192.0.2.1", 403],
    [undefined, 403],
  ]) {
    const headers = host ? { host } : {};
    const request = new NextRequest("http://localhost:3000/api/auth", { headers });
    assert.equal(proxy(request).status, expected, String(host));
  }
});

test("vaultFetch captures validated X-Vault-Build headers and formats commit links", async (t) => {
  const notifications = [];
  const unsubscribe = subscribeBackendBuildSha(() => notifications.push(getBackendBuildSha()));
  try {
    t.mock.method(globalThis, "fetch", async () =>
      Response.json({ ok: true }, { headers: { "X-Vault-Build": "a1b2c3d4e5f67890" } }),
    );

    await vaultFetch("/api/me");
    assert.equal(getBackendBuildSha(), "a1b2c3d4e5f67890");
    assert.deepEqual(notifications, ["a1b2c3d4e5f67890"]);

    t.mock.method(globalThis, "fetch", async () =>
      Response.json({ ok: true }, { headers: { "X-Vault-Build": "not a sha" } }),
    );
    await vaultFetch("/api/me");
    assert.equal(getBackendBuildSha(), "a1b2c3d4e5f67890");
    assert.equal(notifications.length, 1);

    assert.equal(formatShortBuildSha("a1b2c3d4e5f67890"), "a1b2c3d");
    assert.equal(formatShortBuildSha("dev"), "dev");
    assert.equal(
      buildCommitUrl("a1b2c3d4e5f67890"),
      "https://github.com/da25/vault/commit/a1b2c3d4e5f67890",
    );
    assert.equal(buildCommitUrl("dev"), null);

    const err = new VaultError(
      "Service Unavailable",
      new Response(null, {
        status: 503,
        headers: { "X-Request-ID": "0123456789abcdef", "X-Vault-Build": "fedcba9876543210" },
      }),
    );
    assert.equal(formatErrorDiagnostics(err), "UI dev · API fedcba9 · Req 0123456789abcdef");
  } finally {
    unsubscribe();
  }
});
