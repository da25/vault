# AGENTS — real_debrid_vault frontend

Next.js 16 App Router frontend for the Real Debrid Vault film browser.

## Stack
- Next.js 16, React 19, TypeScript
- Tailwind CSS v4
- shadcn/ui (components in `src/components/ui/`)
- framer-motion (card animations)
- @tanstack/react-query (data fetching)
- lucide-react (icons)

## Key files

| File | Purpose |
|------|---------|
| `src/app/page.tsx` | Server component, wraps MovieBrowser in Suspense |
| `src/app/layout.tsx` | Root layout, dark theme, QueryClient provider |
| `src/app/providers.tsx` | ReactQueryClientProvider (per-request QueryClient) |
| `src/components/MovieBrowser.tsx` | Main orchestrator — state, queue, shift-select |
| `src/components/MovieCard.tsx` | Individual poster card with hover + queue button |
| `src/components/MovieGrid.tsx` | Responsive 6-col grid, skeletons, empty state |
| `src/components/QueueBar.tsx` | Fixed bottom bar, appears when queue populated |
| `src/components/Header.tsx` | Sticky header, search, sort, sync/extract buttons |
| `src/lib/api.ts` | Typed API client (relative URLs, proxied to :8766) |
| `src/types/movies.ts` | TypeScript types for MovieRead, SyncStatus etc. |
| `next.config.ts` | Rewrites `/api/*` → `localhost:8766`, TMDB image domain |

## API proxy

All `/api/*` calls are rewritten to `http://localhost:8766` via `next.config.ts`.
No hardcoded backend URLs in components — use relative paths only.

## Dev server

```sh
npm run dev   # http://localhost:3000
```

## Rules (from vercel-react-best-practices skill)
- Server Components by default; `"use client"` only for event handlers / hooks / browser APIs
- QueryClient via `useState(() => new QueryClient())` — never module-level singleton
- All sub-components defined at module scope (not inline) to prevent unnecessary rerenders
- Functional setState (`setQueue(q => ...)`) throughout
- `next/image` with `fill` + `sizes` for all poster images
- Dynamic imports for heavy operations (triggerSync, triggerExtract)
- `optimizePackageImports: ["lucide-react"]` in next.config.ts to avoid barrel import costs

## Empty state
When DB has no movies, the UI shows a "No films yet" state with Sync and Extract buttons.
Run `POST /api/sync` then `POST /api/sync/extract` to populate.

<!-- BEGIN:nextjs-agent-rules -->

## This is NOT the Next.js you know

This version has breaking changes — APIs, conventions, and file structure may all differ from your training data. Read the relevant guide in `node_modules/next/dist/docs/` (resolved from this file's directory; in monorepos the `next` package may not be visible from the repo root) before writing any code. Heed deprecation notices.

This block is written and re-added by `next dev` — verify at `node_modules/next/dist/server/lib/generate-agent-files.js`. Removing it from a diff only re-creates the uncommitted change; committing it with your work keeps the tree clean.

<!-- END:nextjs-agent-rules -->
