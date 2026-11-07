import { execFileSync } from "node:child_process";
import { readFileSync, writeFileSync } from "node:fs";
import { fileURLToPath } from "node:url";
import openapiTS, { astToString } from "openapi-typescript";

const root = fileURLToPath(new URL("../../../", import.meta.url));
const output = new URL("../src/lib/schema.d.ts", import.meta.url);
const document = execFileSync(process.env.VAULT_PYTHON || root + ".venv/bin/python", [
  "-B", "-c", "import json; from real_debrid_vault.main import app; print(json.dumps(app.openapi()))",
], { cwd: root, env: { ...process.env, PYTHONPATH: root + "apps/backend-python/src" }, encoding: "utf8" });
const schema = "// Generated from FastAPI. Run npm run generate:api.\n" + astToString(await openapiTS(JSON.parse(document)));
if (process.argv.includes("--check")) {
  if (schema !== readFileSync(output, "utf8")) {
    console.error("OpenAPI contract drift. Run npm run generate:api.");
    process.exitCode = 1;
  }
} else {
  writeFileSync(output, schema);
}
