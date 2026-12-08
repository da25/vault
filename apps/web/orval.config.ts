import { defineConfig } from "orval";

export default defineConfig({
  vault: {
    input: {
      target:
        process.env.VAULT_OPENAPI_FILE ??
        process.env.VAULT_OPENAPI_URL ??
        "../media-library/openapi.json",
    },
    output: {
      target: "./src/lib/api/vault.ts",
      client: "react-query",
      httpClient: "fetch",
      mode: "split",
      clean: true,
      formatter: "oxfmt",
      override: {
        mutator: {
          path: "./src/lib/http.ts",
          name: "vaultFetch",
        },
        fetch: {
          includeHttpResponseReturnType: false,
          runtimeImplementationStyle: "shared",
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
