import { readFileSync, writeFileSync } from "node:fs";
import { fileURLToPath } from "node:url";
import { generate } from "orval";

const configPath = fileURLToPath(new URL("../orval.config.ts", import.meta.url));
const outputPath = fileURLToPath(new URL("../src/lib/generated-api.ts", import.meta.url));
const before = readFileSync(outputPath, "utf8");

await generate(configPath);
const after = readFileSync(outputPath, "utf8");

if (before !== after) {
  writeFileSync(outputPath, before);
  console.error("OpenAPI contract drift. Run npm run generate:api.");
  process.exitCode = 1;
}
