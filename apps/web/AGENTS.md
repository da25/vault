# Vault frontend

- Routes/layouts live in `src/app`; connection and media UI live in `src/features`.
- Use the generated client in `src/lib/api/vault.ts` with the shared transport in `src/lib/http.ts`. Regenerate with `npm run generate:api`.
- Use the same-origin proxy. Keep browser requests relative and both development listeners loopback-only.
- Use semantic controls, visible focus, separate loading and error states, and `next/image` for remote artwork.

- Keep horizontal artwork cards without hover titles. Load all media automatically.
- Previews expand from and collapse into their own card, scroll with it, and soften neighbors.
  Hover/focus restores neighboring artwork. Preserve Escape, focus return and reduced motion.
- Trailers start with sound, loop and resume while mounted. If autoplay is blocked, offer an
  explicit play action; never silently mute. Interface sounds are separate, enabled by default,
  and respect the user's saved preference.
- Use CSS tokens in `src/features/vault/styles/vault.css` and existing Base UI/native controls. Keep routine
  actions in the menu; avoid extra UI chrome. Desktop is the current priority.

<!-- BEGIN:nextjs-agent-rules -->

## This is NOT the Next.js you know

This version has breaking changes — APIs, conventions, and file structure may all differ from your training data. Read the relevant guide in `node_modules/next/dist/docs/` (resolved from this file's directory; in monorepos the `next` package may not be visible from the repo root) before writing any code. Heed deprecation notices.

This block is written and re-added by `next dev` — verify at `node_modules/next/dist/server/lib/generate-agent-files.js`. Removing it from a diff only re-creates the uncommitted change; committing it with your work keeps the tree clean.

<!-- END:nextjs-agent-rules -->
