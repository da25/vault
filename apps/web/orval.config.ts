import { defineConfig } from "orval";

export default defineConfig({
  vault: {
    input: {
      target:
        process.env.VAULT_OPENAPI_FILE ??
        process.env.VAULT_OPENAPI_URL ??
        "../media-library/openapi.json",
      override: {
        // SpringDoc emits a circular allOf/oneOf discriminator for ConnectionAuthorization without
        // explicit status literals on Pending/Completed. Add the mapping before validation so Orval
        // emits a clean discriminated union (`Pending | Completed`) on `status`.
        transformer: (spec) => {
          const schemas = spec.components?.schemas as Record<string, Record<string, unknown>> | undefined;
          const auth = schemas?.ConnectionAuthorization as
            | { discriminator?: { propertyName?: string; mapping?: Record<string, string> } }
            | undefined;
          if (auth?.discriminator?.propertyName === "status") {
            auth.discriminator.mapping = {
              PENDING: "#/components/schemas/Pending",
              COMPLETED: "#/components/schemas/Completed",
            };
            const pending = schemas?.Pending as { allOf?: Array<{ properties?: Record<string, unknown> }> } | undefined;
            const completed = schemas?.Completed as { allOf?: Array<{ properties?: Record<string, unknown> }> } | undefined;
            if (pending?.allOf?.[1]?.properties) {
              pending.allOf[1].properties.status = { type: "string", enum: ["PENDING"] };
            }
            if (completed?.allOf?.[1]?.properties) {
              completed.allOf[1].properties.status = { type: "string", enum: ["COMPLETED"] };
            }
          }
          return spec;
        },
      },
    },
    output: {
      target: "./src/lib/generated-api.ts",
      client: "react-query",
      httpClient: "fetch",
      mode: "single",
      clean: false,
      override: {
        mutator: {
          path: "./src/lib/http.ts",
          name: "vaultFetch",
        },
        fetch: {
          includeHttpResponseReturnType: false,
        },
        query: {
          version: 5,
        },
        operations: {
          listMedia: {
            query: {
              useQuery: false,
              useInfinite: true,
              useInfiniteQueryParam: "cursor",
            },
          },
        },
      },
    },
  },
});
