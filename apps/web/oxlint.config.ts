import { defineConfig } from "oxlint";
import pluginQuery from "@tanstack/eslint-plugin-query";

export default defineConfig({
  plugins: ["typescript", "react", "nextjs", "jsx-a11y", "import"],
  jsPlugins: ["@tanstack/eslint-plugin-query"],
  options: {
    typeAware: true,
  },
  rules: {
    ...pluginQuery.configs.recommended.rules,
    "jsx-a11y/prefer-tag-over-role": "off",
  },
  overrides: [
    {
      files: ["tests/**/*.mjs"],
      rules: {
        // node:test collects top-level test() promises automatically.
        "typescript/no-floating-promises": "off",
      },
    },
  ],
  ignorePatterns: [".next/**", "out/**", "build/**", "next-env.d.ts", "src/lib/api/**"],
});
