import assert from "node:assert/strict";
import { execFileSync } from "node:child_process";
import test from "node:test";

function proxyTarget(overrides = {}) {
  const env = { ...process.env };
  delete env.SERVER_PORT;
  delete env.VAULT_BACKEND_URL;
  Object.assign(env, overrides);
  return execFileSync(process.execPath, [
    "--experimental-strip-types", "--input-type=module", "-e",
    "const config = (await import('./next.config.ts')).default; console.log((await config.rewrites())[0].destination);",
  ], { cwd: new URL("../", import.meta.url), env, encoding: "utf8", stdio: ["ignore", "pipe", "pipe"] }).trim();
}

test("proxy keeps its default and follows configured API port or explicit URL", () => {
  assert.equal(proxyTarget(), "http://127.0.0.1:8766/api/:path*");
  assert.equal(proxyTarget({ SERVER_PORT: "18766" }), "http://127.0.0.1:18766/api/:path*");
  assert.equal(proxyTarget({ SERVER_PORT: "18766", VAULT_BACKEND_URL: "http://localhost:28766" }), "http://localhost:28766/api/:path*");
});

test("proxy rejects invalid TCP ports", () => {
  for (const port of ["0", "65536", "invalid"]) {
    assert.throws(() => proxyTarget({ SERVER_PORT: port }));
  }
});
