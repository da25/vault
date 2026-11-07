import assert from "node:assert/strict";
import test from "node:test";
import { NextRequest } from "next/server.js";
import { requireSuccess, unwrap, VaultError } from "../src/lib/client.ts";
import { proxy } from "../src/proxy.ts";

test("API failures preserve validated support metadata", () => {
  const response = new Response(null, {
    status: 503,
    headers: { "X-Request-ID": "0123456789abcdef", "X-Vault-Build": "1234567" },
  });
  assert.throws(
    () => requireSuccess({ response, error: { type: "temporal_unavailable", title: "Service Unavailable", detail: "Try again", status: 503 } }),
    (error) => error instanceof VaultError && error.message === "Try again" &&
      error.status === 503 && error.requestId === "0123456789abcdef" && error.build === "1234567",
  );
});

test("malformed diagnostic metadata falls back to the HTTP status", () => {
  const response = new Response(null, {
    status: 502,
    headers: { "X-Request-ID": "invalid request id", "X-Vault-Build": "not a revision" },
  });
  assert.throws(
    () => unwrap({ response, error: "Bad gateway" }),
    (error) => error instanceof VaultError && error.message === "Vault request failed (502)" &&
      error.requestId === undefined && error.build === undefined,
  );
});

test("the API proxy accepts loopback and rejects remote and missing Host headers", () => {
  for (const [host, expected] of [
    ["localhost:3000", 200], ["127.0.0.1", 200], ["localhost.evil.test", 403],
    ["192.0.2.1", 403], [undefined, 403],
  ]) {
    const headers = host ? { host } : {};
    const request = new NextRequest("http://localhost:3000/api/auth", { headers });
    assert.equal(proxy(request).status, expected, String(host));
  }
});
