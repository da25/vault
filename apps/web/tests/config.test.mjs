import assert from "node:assert/strict";
import { execFileSync } from "node:child_process";
import test from "node:test";

function proxyRewrites(overrides = {}) {
  const env = { ...process.env };
  delete env.SERVER_PORT;
  delete env.VAULT_BACKEND_URL;
  Object.assign(env, overrides);
  const output = execFileSync(
    process.execPath,
    [
      "--experimental-strip-types",
      "--input-type=module",
      "-e",
      "const config = (await import('./next.config.ts')).default; console.log(JSON.stringify(await config.rewrites()));",
    ],
    {
      cwd: new URL("../", import.meta.url),
      env,
      encoding: "utf8",
      stdio: ["ignore", "pipe", "pipe"],
    },
  ).trim();
  return JSON.parse(output);
}

test("proxy keeps its default and follows configured API port or explicit URL", () => {
  assert.deepEqual(proxyRewrites(), [
    { source: "/api/:path*", destination: "http://127.0.0.1:8080/api/:path*" },
    { source: "/oauth2/:path*", destination: "http://127.0.0.1:8080/oauth2/:path*" },
    { source: "/login/oauth2/:path*", destination: "http://127.0.0.1:8080/login/oauth2/:path*" },
    { source: "/logout", destination: "http://127.0.0.1:8080/logout" },
  ]);
  assert.equal(
    proxyRewrites({ SERVER_PORT: "18080" })[0].destination,
    "http://127.0.0.1:18080/api/:path*",
  );
  assert.equal(
    proxyRewrites({ SERVER_PORT: "18080", VAULT_BACKEND_URL: "http://localhost:28080" })[0]
      .destination,
    "http://localhost:28080/api/:path*",
  );
});

test("proxy rejects invalid TCP ports", () => {
  for (const port of ["0", "65536", "invalid"]) {
    assert.throws(() => proxyRewrites({ SERVER_PORT: port }));
  }
});
