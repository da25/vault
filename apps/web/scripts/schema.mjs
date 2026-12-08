import { existsSync, mkdtempSync, readFileSync, rmSync, writeFileSync } from "node:fs";
import { tmpdir } from "node:os";
import { join } from "node:path";
import { fileURLToPath } from "node:url";
import { generate } from "orval";

const output = fileURLToPath(new URL("../src/lib/generated-api.ts", import.meta.url));
const mutatorPath = fileURLToPath(new URL("../src/lib/mutator.ts", import.meta.url));
const defaultContract = fileURLToPath(new URL("../../media-library/openapi.json", import.meta.url));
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

const workDir = mkdtempSync(join(tmpdir(), "vault-orval-"));
try {
  const spec = JSON.parse(raw);
  // SpringDoc emits a circular allOf/oneOf discriminator for ConnectionAuthorization without
  // explicit status literals on Pending/Completed. Normalize the discriminator mapping so Orval
  // generates a proper discriminated union on `status: "PENDING" | "COMPLETED"`.
  const schemas = spec?.components?.schemas;
  if (schemas?.ConnectionAuthorization?.discriminator?.propertyName === "status") {
    schemas.ConnectionAuthorization.discriminator.mapping = {
      PENDING: "#/components/schemas/Pending",
      COMPLETED: "#/components/schemas/Completed",
    };
    if (schemas.Pending?.allOf?.[1]?.properties) {
      schemas.Pending.allOf[1].properties.status = { type: "string", enum: ["PENDING"] };
    }
    if (schemas.Completed?.allOf?.[1]?.properties) {
      schemas.Completed.allOf[1].properties.status = { type: "string", enum: ["COMPLETED"] };
    }
  }

  const specPath = join(workDir, "openapi.json");
  const targetPath = join(workDir, "generated-api.ts");
  writeFileSync(specPath, JSON.stringify(spec));

  await generate({
    input: { target: specPath },
    output: {
      target: targetPath,
      client: "fetch",
      mode: "single",
      clean: false,
      override: {
        mutator: {
          path: mutatorPath,
          name: "vaultFetch",
        },
        fetch: {
          includeHttpResponseReturnType: false,
        },
      },
    },
  });

  let generated = readFileSync(targetPath, "utf8");
  // Normalize the mutator import path from the temp dir to the sibling module.
  generated = generated.replace(/from ['"][^'"]*mutator(?:\.ts)?['"];/, 'from "./mutator.ts";');
  generated = "// Generated from media-library OpenAPI via Orval. Run npm run generate:api.\n" + generated;

  if (process.argv.includes("--check")) {
    if (!existsSync(output) || generated !== readFileSync(output, "utf8")) {
      console.error("OpenAPI contract drift. Run npm run generate:api.");
      process.exitCode = 1;
    }
  } else {
    writeFileSync(output, generated);
  }
} finally {
  rmSync(workDir, { recursive: true, force: true });
}
