# AGENTS — real_debrid_vault frontend

Next.js 16 App Router frontend for the Real Debrid Vault film browser.

## Stack
- Next.js 16, React 19, TypeScript
- Tailwind CSS v4
- shadcn/ui (components in `src/components/ui/`)
- framer-motion (card animations)
- @tanstack/react-query (data fetching)
- react-youtube (trailer playback)
- lucide-react (icons)

## Key files

| File | Purpose |
|------|---------|
| `src/app/page.tsx` | Root: shows ConnectPage if RD not connected, else TrailerBrowser |
| `src/app/layout.tsx` | Root layout, dark theme, QueryClient provider |
| `src/app/providers.tsx` | ReactQueryClientProvider (per-request QueryClient) |
| `src/components/TrailerBrowser.tsx` | 3-col grid, ESC to close, haze effect on background cards |
| `src/components/TrailerCard.tsx` | Card with thumbnail + expanded floating player (react-youtube) |
| `src/components/ConnectPage.tsx` | RD OAuth device flow UI — shown on first run |
| `src/components/Header.tsx` | Sticky header, sort dropdown, search |
| `src/lib/api.ts` | Typed API client (relative URLs, proxied to :8766) |
| `src/types/movies.ts` | TypeScript types (auto-generated from OpenAPI — run `npm run generate:api`) |
| `next.config.ts` | Rewrites `/api/*` → `localhost:8766`, image domains |

## API proxy

All `/api/*` calls are rewritten to `http://localhost:8766` via `next.config.ts`.
No hardcoded backend URLs in components — use relative paths only.

## Types regeneration

After backend schema changes:
```sh
npm run generate:api   # reads http://localhost:8766/api/openapi.json → updates src/types/schema.d.ts
```

## Dev server

```sh
npm run dev   # http://localhost:3000
```

## Rules
- `"use client"` only for event handlers / hooks / browser APIs — server components by default
- QueryClient via `useState(() => new QueryClient())` — never module-level singleton
- All sub-components defined at module scope (not inline) — prevents unnecessary rerenders
- `next/image` with `fill` + `sizes` for all images

## Trailer card behaviour

- Click card → floats to 175% width (edge-aware positioning), plays YouTube trailer
- 1.5s mask overlay hides YouTube initial pause button
- Background cards: `opacity-75 grayscale-[25%] blur-[2px]` (clears on hover)
- Bottom bar shows version buttons with quality + size (e.g. "4K · 22G")
- Clicking a version calls `POST /api/play` → opens in IINA
- ESC closes expanded card

<!-- BEGIN:nextjs-agent-rules -->

## This is NOT the Next.js you know

This version has breaking changes — APIs, conventions, and file structure may all differ from your training data. Read the relevant guide in `node_modules/next/dist/docs/` (resolved from this file's directory; in monorepos the `next` package may not be visible from the repo root) before writing any code. Heed deprecation notices.

This block is written and re-added by `next dev` — verify at `node_modules/next/dist/server/lib/generate-agent-files.js`. Removing it from a diff only re-creates the uncommitted change; committing it with your work keeps the tree clean.

<!-- END:nextjs-agent-rules -->
