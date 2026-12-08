import { defineConfig } from "oxlint";

export default defineConfig({
  plugins: ["typescript", "react", "nextjs", "jsx-a11y", "import"],
  options: {
    typeAware: true,
  },
  rules: {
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
