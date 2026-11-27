import { existsSync, readFileSync, writeFileSync } from "node:fs";
import openapiTS, { astToString } from "openapi-typescript";

const output = new URL("../src/lib/schema.d.ts", import.meta.url);
const defaultContract = new URL("../../media-library/openapi.json", import.meta.url);
const file = process.env.VAULT_OPENAPI_FILE;
const explicitUrl = process.env.VAULT_OPENAPI_URL;
let raw;
if (file) {
  raw = readFileSync(file, "utf8");
} else if (!explicitUrl && existsSync(defaultContract)) {
  raw = readFileSync(defaultContract, "utf8");
} else {
  const url = explicitUrl ?? `http://127.0.0.1:${process.env.SERVER_PORT ?? 8080}/v3/api-docs`;
  const response = await fetch(url);
  if (!response.ok) {
    throw new Error(`Failed to fetch Kotlin OpenAPI spec from ${url} (${response.status})`);
  }
  raw = await response.text();
}
const schema = "// Generated from media-library OpenAPI. Run npm run generate:api.\n" + astToString(await openapiTS(JSON.parse(raw)));
if (process.argv.includes("--check")) {
  if (schema !== readFileSync(output, "utf8")) {
    console.error("OpenAPI contract drift. Run npm run generate:api.");
    process.exitCode = 1;
  }
} else {
  writeFileSync(output, schema);
}
