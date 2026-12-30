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
import { logo } from "../src/lib/api/vault.ts";
import {
  isTerminalPollError,
  pollAuthorization,
} from "../src/features/vault/accounts/pollAuthorization.ts";
import {
  isSyncActive,
  effectiveWatchFilter,
  fetchLibraryCopies,
} from "../src/features/vault/lib/queries.ts";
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
    assert.equal(url.pathname, "/api/library/movies/movie-id/copies");
    assert.equal(url.searchParams.get("limit"), "100");
    assert.equal(url.searchParams.get("cursor") ?? undefined, cursors[requests]);
    assert.equal(init?.signal, signal);
    assert.equal(init?.credentials, "same-origin");
    const items = copies.slice(requests * 100, (requests + 1) * 100);
    requests += 1;
    return Response.json({ items, nextCursor: cursors[requests] ?? null });
  });

  assert.deepEqual(await fetchLibraryCopies("movie-id", signal), copies);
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
    fetchLibraryCopies("movie-id"),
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
    assert.equal(
      formatErrorDiagnostics(err),
      "UI dev · API fedcba9 · HTTP 503 · Req 0123456789abcdef",
    );
  } finally {
    unsubscribe();
  }
});

test("saved watch filters only apply with a linked watchlist account", () => {
  for (const filter of ["WATCHED", "UNWATCHED", "ALL"]) {
    assert.equal(effectiveWatchFilter(filter, false), "ALL");
    assert.equal(effectiveWatchFilter(filter, true), filter);
  }
});

test("authorization denial stops without replaying the poll", async (t) => {
  let polls = 0;
  t.mock.method(globalThis, "fetch", async (url) => {
    if (url === "/api/auth/csrf")
      return Response.json({ headerName: "X-CSRF-TOKEN", token: "first" });
    polls++;
    return Response.json(
      { type: "urn:media-library:authorization-denied", detail: "Access denied" },
      { status: 403 },
    );
  });
  await assert.rejects(
    vaultFetch("/poll", { method: "POST" }),
    (err) =>
      err instanceof VaultError && err.problemType === "urn:media-library:authorization-denied",
  );
  assert.equal(polls, 1);
});

test("a CSRF rejection refreshes the token and retries once", async (t) => {
  let polls = 0;
  t.mock.method(globalThis, "fetch", async (url, init) => {
    if (url === "/api/auth/csrf")
      return Response.json({ headerName: "X-CSRF-TOKEN", token: "fresh" });
    polls++;
    if (polls === 1)
      return new Response(null, { status: 403, headers: { "X-Vault-Csrf-Invalid": "1" } });
    assert.equal(init.headers.get("X-CSRF-TOKEN"), "fresh");
    return Response.json({ ok: true });
  });
  assert.deepEqual(await vaultFetch("/poll", { method: "POST" }), { ok: true });
  assert.equal(polls, 2);
});

test("provider errors retain the retry delay and safe diagnostics", () => {
  const error = new VaultError(
    "Try later",
    new Response(null, { status: 429, headers: { "Retry-After": "90" } }),
    {
      type: "urn:media-library:provider-rate-limited",
    },
  );
  assert.equal(error.retryAfterSeconds, 90);
  assert.match(formatErrorDiagnostics(error), /HTTP 429 · provider-rate-limited/);
});

test("a paused sync still needs polling", () => {
  for (const status of ["RUNNING", "PAUSED"]) assert.equal(isSyncActive({ status }), true);
  for (const status of ["FAILED", "COMPLETED", "CANCELED", "TIMED_OUT", "TERMINATED"])
    assert.equal(isSyncActive({ status }), false);
});

test("the transport distinguishes JSON, SVG, no content and invalid successes", async (t) => {
  const responses = [
    Response.json(0),
    new Response("<svg/>", { headers: { "content-type": "image/svg+xml;charset=UTF-8" } }),
    new Response(null, { status: 204 }),
    new Response("<html>proxy</html>", { headers: { "content-type": "text/html" } }),
    new Response("{", { headers: { "content-type": "application/json" } }),
  ];
  t.mock.method(globalThis, "fetch", async () => responses.shift());
  assert.equal(await vaultFetch("/count"), 0);
  assert.equal(await (await logo("simkl")).text(), "<svg/>");
  assert.equal(await vaultFetch("/empty"), undefined);
  await assert.rejects(vaultFetch("/html"), VaultError);
  await assert.rejects(vaultFetch("/bad"), VaultError);
});

test("only a completed approval for this attempt can connect the account", async (t) => {
  const signal = new AbortController().signal;
  const attempt = {
    id: "abc",
    provider: "simkl",
    status: "PENDING",
    flow: { pollIntervalSeconds: 5 },
  };
  const completed = { id: "abc", provider: "simkl", status: "COMPLETED", connectionId: "account" };
  const responses = [
    Response.json(attempt, { status: 202, headers: { "Retry-After": "9" } }),
    Response.json(attempt, { status: 202 }),
    Response.json(attempt),
    Response.json(completed, { status: 202 }),
    Response.json({ ...completed, id: "different" }),
    Response.json({ ...completed, connectionId: "" }),
    Response.json(completed),
  ];
  t.mock.method(globalThis, "fetch", async (url) =>
    url === "/api/auth/csrf"
      ? Response.json({ headerName: "X-CSRF-TOKEN", token: "test" })
      : responses.shift(),
  );
  const poll = () => pollAuthorization(attempt, signal);
  assert.deepEqual(await poll(), { status: "PENDING", retryAfterSeconds: 9 });
  assert.deepEqual(await poll(), { status: "PENDING", retryAfterSeconds: 5 });
  for (let i = 0; i < 4; i++) await assert.rejects(poll(), VaultError);
  assert.deepEqual(await poll(), completed);
});

test("device approval stops on permanent errors and retries transient failures", () => {
  const problem = (status, type) =>
    new VaultError("poll", new Response(null, { status }), { type });
  for (const status of [200, 202, 400, 401, 403, 404, 409, 410]) {
    assert.equal(isTerminalPollError(problem(status)), true);
  }
  for (const status of [408, 429, 502, 503]) {
    assert.equal(isTerminalPollError(problem(status)), false);
  }
  assert.equal(isTerminalPollError(problem(409, "urn:media-library:connection-busy")), false);
  assert.equal(isTerminalPollError(new TypeError("network unavailable")), false);
});
