# Product

<!-- impeccable:product-schema 1 -->

## Platform

web

## Users

- **Primary user:** A single personal owner (cinema enthusiast) browsing their own movie collection and watchlist from a desktop, laptop, or living-room browser, typically in a dim or dark viewing environment.
- **Core job:** Decide what to watch from owned Real-Debrid releases or tracked Simkl watchlist titles, inspect release quality and trailers without noise, launch playback directly into a native external player (VLC or IINA) or copy a direct stream URL, and keep watchlist/watched state in sync.

## Product Purpose

Vault is a personal cinema shelf and native-player launcher over the owner's Real-Debrid library, paired with two-way Simkl watchlist and watched-state tracking and TMDB search/cast discovery. It exists to make picking a film and starting high-bitrate local playback feel immediate, calm, and uncluttered. Success means zero friction between opening Vault, verifying the best available release (4K/HD, HDR/DV, audio format, file size), launching playback, and keeping Simkl state accurate.

## Positioning

Unlike commercial streaming storefronts driven by algorithmic upsells and promotional noise—or heavy media-server admin consoles packed with management chrome—Vault is a quiet, artwork-first personal catalog that treats owned Real-Debrid streams and native desktop players as first-class citizens, with real-time two-way Simkl state and zero fabricated metadata.

## Operating Context

- **Routes & workflows:** Library (`/library`) for owned playable releases, Watchlist (`/watchlist`) for planned and tracked titles, Media Detail (`/media/[...slug]`) for trailer preview, release selection, cast, and Simkl recommendations/similar titles, and Accounts (`/accounts`) for connecting Real-Debrid and Simkl.
- **External ecosystem:** Real-Debrid (stream resolution and owned torrent/download inventory), Simkl (two-way watchlist/watched sync, automatic playback check-in on Play, user recommendations and similar titles), TMDB (title search and cast/portraits), and Debrid Media Manager (DMM) as the outbound acquisition path for unowned titles.
- **Playback handoff:** Launches native external players (`vlc://`, `iina://`) or copies direct stream URLs; playback itself happens outside the browser.

## Capabilities and Constraints

- **Symbol-first, minimal-word interface:** Prefer canonical media marks, icons, and scannable metadata over prose labels, explanatory banners, or redundant copy.
- **Real data only:** Never fabricate ratings, reviews, release specs, telemetry, or placeholder catalog entries; show only verified data from Real-Debrid, Simkl, and TMDB, and omit sections cleanly when upstream data is absent.
- **Upstream rate & auth boundaries:** Simkl write operations are paced (`1 POST/sec`) with automatic backoff; TMDB remains required for search and cast portraits because Simkl search requires user tokens and lacks cast portraits.
- **Explicitly deferred / undecided:** Global `⌘K` command palette (planned for a future milestone; current search pill navigates to `/library?q=`), multi-user sharing, and mobile-first optimization (desktop/living-room browser is the primary target for now).

## Brand Commitments

- **Name:** Vault
- **Voice:** Quiet, direct, restrained—no marketing hype, no cheerful filler, no streaming-platform clutter.
- **Binding product posture:** Artwork and film identity lead; interface chrome recedes until needed.

## Evidence on Hand

- Live production web app (`apps/web`) and Kotlin/Spring backend (`apps/media-library`) with real Real-Debrid, Simkl, and TMDB integrations.
- Validated visual prototype worktree preserved at `.playground/next/sorrel/worktree` (`/next` and `/next/system`).
- Real upstream assets: Simkl fanart/posters/logos, TMDB backdrops/cast portraits, YouTube trailers. No marketing testimonials, user surveys, or external press exist and none should be fabricated.

## Product Principles

1. **Cinema first, chrome second:** Let film artwork, title marks, and trailers carry the room; keep navigation and controls minimal and out of the way.
2. **Symbols over sentences:** Communicate technical quality, source status, and actions through recognizable marks and consistent iconography rather than wordy UI copy.
3. **One click to play, zero admin friction:** Surface the highest-value action (play or acquire via DMM) immediately on every title without burying it behind settings or modals.
4. **Truthful state everywhere:** Library ownership, Simkl watchlist/watched status, and release metadata must reflect live backend truth without optimistic illusions or fake fallbacks.
5. **Deliberate calm:** Every transition, reveal, and interaction should feel composed and unhurried—never twitchy, noisy, or attention-seeking.

## Accessibility & Inclusion

- **Dark-room viewing comfort:** High readability without harsh glare in low-light rooms, meeting WCAG AA contrast for interactive controls and readable text.
- **Keyboard & motion respect:** Full keyboard navigability across shelf, dock, and media detail controls (including `/` for search and future `⌘K` support), clear `:focus-visible` states, and full respect for `prefers-reduced-motion`.
