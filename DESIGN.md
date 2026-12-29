---
name: Vault
description: Quiet obsidian personal cinema shelf and native-player launcher.
colors:
  carbon: "#08080a"
  graphite: "#141417"
  stage-void: "#0b0b0d"
  popover-glass: "rgb(18 18 22 / 0.94)"
  dock-glass: "rgb(10 10 10 / 0.9)"
  smoke-glass: "rgb(255 255 255 / 0.04)"
  smoke-glass-hover: "rgb(255 255 255 / 0.09)"
  smoke-glass-active: "rgb(255 255 255 / 0.14)"
  chalk-white: "#f4f4f5"
  pure-white: "#ffffff"
  silver-secondary: "#d4d4d8"
  steel-muted: "#a1a1aa"
  dim-label: "#71717a"
  ink-on-light: "#09090b"
  phosphor-green: "#6ee7b7"
  error-red: "#f87171"
  danger-ink: "#ffadad"
typography:
  display:
    fontFamily: '-apple-system, BlinkMacSystemFont, "SF Pro Display", "SF Pro Text", system-ui, sans-serif'
    fontSize: "1.75rem"
    fontWeight: 600
    lineHeight: 1.15
    letterSpacing: "-0.025em"
  headline:
    fontFamily: '-apple-system, BlinkMacSystemFont, "SF Pro Display", "SF Pro Text", system-ui, sans-serif'
    fontSize: "1.125rem"
    fontWeight: 600
    lineHeight: 1.25
    letterSpacing: "-0.015em"
  title:
    fontFamily: '-apple-system, BlinkMacSystemFont, "SF Pro Display", "SF Pro Text", system-ui, sans-serif'
    fontSize: "0.9375rem"
    fontWeight: 600
    lineHeight: 1.25
    letterSpacing: "-0.01em"
  body:
    fontFamily: '-apple-system, BlinkMacSystemFont, "SF Pro Display", "SF Pro Text", system-ui, sans-serif'
    fontSize: "0.875rem"
    fontWeight: 400
    lineHeight: 1.5
  control:
    fontFamily: '-apple-system, BlinkMacSystemFont, "SF Pro Display", "SF Pro Text", system-ui, sans-serif'
    fontSize: "0.78125rem"
    fontWeight: 500
    lineHeight: 1.2
    letterSpacing: "-0.005em"
  label:
    fontFamily: '-apple-system, BlinkMacSystemFont, "SF Pro Display", "SF Pro Text", system-ui, sans-serif'
    fontSize: "0.6875rem"
    fontWeight: 500
    lineHeight: 1.2
  mono:
    fontFamily: "ui-monospace, SFMono-Regular, Menlo, monospace"
    fontSize: "0.75rem"
    fontWeight: 500
    lineHeight: 1.2
rounded:
  card: "8px"
  popover: "10px"
  stage: "12px"
  dialog: "14px"
  control: "999px"
spacing:
  gutter-min: "16px"
  gutter-max: "32px"
  dock-height: "48px"
  control-height: "30px"
  page-max: "1680px"
components:
  media-control-primary:
    backgroundColor: "{colors.pure-white}"
    textColor: "{colors.ink-on-light}"
    rounded: "{rounded.control}"
    size: "40px"
  media-control-glass:
    backgroundColor: "rgb(0 0 0 / 0.45)"
    textColor: "rgb(255 255 255 / 0.8)"
    rounded: "{rounded.control}"
    size: "36px"
  media-control-ghost:
    backgroundColor: "transparent"
    textColor: "rgb(255 255 255 / 0.75)"
    rounded: "{rounded.control}"
    size: "36px"
  dock-icon-button:
    backgroundColor: "{colors.smoke-glass}"
    textColor: "{colors.steel-muted}"
    rounded: "{rounded.control}"
    size: "30px"
  dock-icon-button-hover:
    backgroundColor: "{colors.smoke-glass-hover}"
    textColor: "{colors.pure-white}"
  sym-play-primary:
    backgroundColor: "{colors.pure-white}"
    textColor: "{colors.ink-on-light}"
    typography: "{typography.control}"
    rounded: "{rounded.control}"
    height: "32px"
    padding: "0 13px"
  sym-pill:
    backgroundColor: "rgb(24 24 28 / 0.68)"
    textColor: "{colors.chalk-white}"
    typography: "{typography.control}"
    rounded: "{rounded.control}"
    height: "32px"
    padding: "0 12px"
  title-card:
    backgroundColor: "{colors.graphite}"
    rounded: "{rounded.card}"
---

# Design System: Vault

## Overview

**Creative North Star: "The Private Screening Room"**

Vault is a darkroom-first cinema interface where film artwork, title logos, and trailers are the sole light sources and all application chrome recedes into frosted obsidian glass. Every surface honors calm, deliberate restraint: navigation stays pinned in a single 48px bar, actions speak through canonical marks and consistent circular controls rather than sentences, and color is reserved almost entirely for cinema frames and truthful status signals.

Vault explicitly rejects streaming-storefront clutter (promotional carousels, marketing copy, crowded status badges on posters), spreadsheet-like release tables, and heavy media-server admin panels. Every route—Library, Watchlist, Media Detail, and Accounts—shares one 1680px canvas, one centered-navigation circular-pill dock, and one unified control hierarchy.

**Key Characteristics:**
- Darkroom monochrome canvas (`#08080a`) where film artwork supplies color and warmth.
- Symbol-first, minimal-word interface with canonical media marks (4K, HD, HDR, Dolby Vision, Atmos, DTS, Remux) and crisp Lucide icons.
- Unified 3-zone sticky dock (Option B: contextual left, dead-center navigation or scroll-revealed title, right utilities) using circular pills (`999px`).
- Stationary 16:9 `TitleCard` frames everywhere with backlit artwork glow on hover and zero corner status badges.
- Deliberate, spring-damped transitions with full `prefers-reduced-motion` compliance.

## Colors

Vault uses an achromatic darkroom palette so film frames never compete with UI chrome; chromatic accents appear only for truthful state (watched/copied confirmation and reconnect/error alerts).

### Primary
- **Pure White** (`#ffffff`): High-contrast primary actions only—Play CTA (`MediaControlButton` primary tier, `sym-play-primary`), active sync-ready state, and primary gate CTAs. Paired with **Ink on Light** (`#09090b`).

### Neutral
- **Carbon** (`#08080a`): Application background (`--bg-canvas`) across every route.
- **Stage Void** (`#0b0b0d`): Trailer stage and deep media container well.
- **Graphite** (`#141417`): Resting surface for `TitleCard` frames (`--surface-card`) before artwork loads.
- **Dock Glass** (`rgb(10 10 10 / 0.9)`): Sticky top dock backdrop with `18px` blur.
- **Popover Glass** (`rgb(18 18 22 / 0.94)`): Floating sheets, select menus, dialogs, and error toasts with `24px` blur.
- **Smoke Glass** (`rgb(255 255 255 / 0.04)` → `0.09` hover → `0.14` active): Translucent control fills for circular dock pills, segmented tabs, and release cards.
- **Chalk White** (`#f4f4f5`): Primary readable text and `:focus-visible` outlines.
- **Silver Secondary** (`#d4d4d8`): Body copy, menu items, and secondary controls.
- **Steel Muted** (`#a1a1aa`): Secondary metadata, resting dock icons, and empty-state copy.
- **Dim Label** (`#71717a`): Placeholders, menu section labels, and subdued metadata.

### Semantic Accents
- **Phosphor Green** (`#6ee7b7` / `emerald-300` on translucent emerald glass): Active watched state on `MediaControlButton` and transient copy-success feedback.
- **Error Red** (`#f87171`) & **Danger Ink** (`#ffadad`): Account reconnection dots, destructive confirmation buttons, and floating error toasts.

**The Artwork-Is-The-Color Rule.** Never introduce decorative brand gradients, purple/indigo accents, or colorful badges onto chrome. Film posters, backdrops, and ambient hover backlights provide all chromatic richness.

**The Hairline Rim Rule.** Define dark-on-dark separation with crisp 1px translucent white rims (`0.06` hairline, `0.09` subtle, `0.20` strong) rather than opaque gray borders or heavy filled boxes.

## Typography

**Display, Body & Control Font:** System UI (`-apple-system, BlinkMacSystemFont, "SF Pro Display", "SF Pro Text", system-ui, sans-serif`) for native zero-FOUT crispness on macOS/iOS and living-room browsers.
**Technical / Code Font:** Monospace (`ui-monospace, SFMono-Regular, Menlo, monospace`) for device pairing codes, build SHAs, and tabular file-size readouts.

### Hierarchy
- **Display** (600, `1.75rem`, `1.15` line-height, `-0.025em` tracking): Gate and onboarding titles (`vault-gate-title`).
- **Headline** (600, `1.125rem`, `1.25` line-height, `-0.015em` tracking): Section headers on detail and account views (Cast, Recommended, Similar).
- **Title** (600, `0.9375rem`, `1.25` line-height, `-0.01em` tracking): Dialog titles and text-fallback card titles when a transparent logo is absent.
- **Body** (400, `0.875rem`, `1.5` line-height): Synopsis prose, dialog descriptions, and empty-state copy.
- **Control** (500–600, `12px–12.5px`, `1.2` line-height, `-0.005em` tracking): Dock tabs, sort/select menus, search input, and action pills.
- **Label** (500, `11px`, `1.2` line-height): Popover group headers, count pills, and micro-metadata.

## Layout

- **Canonical Canvas:** Every route aligns to `--page-max: 1680px` centered via `.vault-container` with responsive horizontal gutters (`--page-gutter: clamp(16px, 2.2vw, 32px)`).
- **Sticky Top Dock:** Single `48px` (`--dock-h`) bar pinned at `top: 0` (`--z-dock: 20`), with left contextual controls, dead-center `VaultTabs` (or scroll-revealed movie title on detail pages), and right search/sync/options cluster.
- **Cinema Shelf Grid:** Strictly 3 columns of 16:9 `TitleCard` frames (`repeat(3, minmax(0, 1fr))`) separated by `--shelf-space` (`clamp(16px, 2.2vw, 32px)`).
- **Z-Index Layers:** Trailer stage (`--z-stage: 12`), top dock (`--z-dock: 20`), popovers (`--z-popover: 60`), toasts (`70`), nested selects (`80`).

**The Flush-Alignment Rule.** Top dock controls, shelf cards, hero content, release rows, and account panels must share the exact same `1680px` outer container and gutter so vertical sightlines align cleanly down every route.

## Elevation & Depth

Vault uses **Tonal & Frosted Depth**: surfaces step subtly from Carbon (`#08080a`) to Graphite (`#141417`) and translucent smoke glass (`backdrop-filter: blur(18px–24px)`), accented by ambient artwork backlighting only when a card is hovered or a trailer stage is open.

### Shadow Vocabulary
- **Card Hairline Rim:** `0 0 0 1px rgb(255 255 255 / 0.06)` (lifts to `0.32` on hover).
- **Trailer Stage Shell:** `0 16px 40px rgb(0 0 0 / 0.52), inset 0 1px 0 rgb(255 255 255 / 0.14), 0 0 0 1px rgb(255 255 255 / 0.14)`.
- **Floating Popover & Toast:** `0 18px 48px rgb(0 0 0 / 0.72)`.
- **Modal Dialog:** `0 24px 64px rgb(0 0 0 / 0.80)`.
- **Primary Play Float:** `0 6px 22px rgb(0 0 0 / 0.45)`.
- **Ambient Backlight Glow:** Blurred (`24px–44px`) duplicate of the film's artwork behind hovered cards (`opacity: 0.38`) and open trailer stages (`opacity: 0.44`).

## Motion & Physicality

**The Continuity Rule ("Never Hard-Cut Transient Chrome").** Nothing in Vault should teleport in or snap out of existence. Controls that appear on hover, scroll, or state change—edge chevrons, sticky dock titles, hero controls, popovers, toasts, and hover backlights—must enter and exit smoothly with gentle opacity and subtle physical travel or scale (`0.92–0.96 → 1`), decelerating with natural weight so the eye tracks every change effortlessly.

- **Scroll-Linked Continuity:** When an element's availability depends on scroll position (such as Cast rail edge shadows and scroll chevrons), tie its opacity continuously to scroll travel over a soft fade zone (`56px`) rather than toggling on a binary threshold or unmounting on the frame it hits zero.
- **Weight & Deceleration:** Prefer smooth `ease-out` / expo-out curves (`cubic-bezier(0.22, 1, 0.36, 1)`) and lightly damped springs (`150ms–240ms`) over linear or jarring snaps. Interactive pills respond immediately on press (`scale: 0.95`) and settle cleanly on release.
- **Keep Exit Nodes Mounted (or Presence-Wrapped):** Avoid bare conditional `{visible && <Control />}` for transient chrome; keep controls mounted with `pointer-events-none`, `aria-hidden`, and `tabIndex={-1}` when inactive (or wrap them in `<AnimatePresence>`) so exit transitions always play to completion.
- **Calm at Rest:** Motion serves orientation, spatial continuity, and tactile confirmation only—never idle bouncing, pulsing, or decorative loops.

## Shapes

- **Circular Pills (`999px`, `--radius-control`):** All dock buttons (`30px`), segmented tab switcher, expanding search pill, `MediaControlButton` tiers (`36px–40px`), action pills (`32px`), and toasts.
- **Crisp Cinema Frames (`8px`, `--radius-card`):** All 16:9 `TitleCard` posters and loading skeletons.
- **Floating Surfaces (`10px–14px`):** Popovers (`10px`), trailer stage (`12px`), dialogs (`14px`), and connect cards (`16px`).

## Components

### MediaControlButton (3-Tier Circular Media Control)
Unified circular control vocabulary shared across `TrailerStage` and the Media Detail hero:
- **Primary (`tier="primary"`):** `40px × 40px` solid Pure White circle (`#fff`, `#09090b` icon) with `0 6px 22px rgba(0,0,0,0.45)` shadow; scales to `1.06` on hover and `0.95` on active. Reserved strictly for Play.
- **Glass (`tier="glass"`):** `36px × 36px` frosted dark circle (`bg-black/45`, `1px` `white/14` rim, `backdrop-blur-md`) for persistent state toggles (`Bookmark` for Watchlist, `Eye` for Watched; `Eye` / `EyeOff` in the Library watch filter). Active state lifts to `white/20` fill and `white/30` rim; Watched uses Phosphor Green tint (`emerald-400/15` fill, `emerald-400/45` rim, `emerald-300` icon).
- **Ghost (`tier="ghost"`):** `36px × 36px` borderless floating Lucide symbol (`white/75`) that reveals a subtle frosted hover disc (`white/14`, `#fff` icon). Reserved strictly for ephemeral viewport chrome (Mute, Fullscreen, Close).

### VaultDock & Navigation Controls
Single `48px` sticky bar with `30px` circular `dock-icon-btn` controls, centered `VaultTabs` pill switcher (`Library` / `Watchlist`), and an expanding `SearchPill` (`30px` collapsed → `240px` expanded on click or `/`). All controls press smoothly (`scale: 0.95`) and expose clear `:focus-visible` rings (`2px solid #f4f4f5`).

### TitleCard (Canonical 16:9 Media Card)
Used identically across Library, Watchlist, Recommended, and Similar sections. Renders 16:9 artwork with a bottom scrim (`transparent 45%` → `rgb(0 0 0 / 0.72)`), bottom-left transparent title logo (max `72%` width, `62px` height) or single-line text fallback, stationary outer frame with `1.03×` inner artwork zoom + `1px` luminous rim + ambient backlight glow on hover, and zero status badges.

### Release Source Rows (Individual Contained Cards)
Stacked translucent cards with full-row click affordance, circular Play trigger, columnar canonical quality marks (`4K`/`HD` prominent, followed by HDR/Dolby Vision, audio, and Remux glyphs), right-aligned tabular file size, and quiet copy-link action.

### PopoverSheet & ConfirmDialog
Frosted dark-glass overlays (`rgb(18 18 22 / 0.94)`, `backdrop-filter: blur(24px)`) with spring-damped entrance (`220ms linear(...)` under `prefers-reduced-motion: no-preference`) and native `<dialog>` modality with `overscroll-behavior: contain`.

## Do's and Don'ts

### Do:
- **Do** align every route to `--page-max: 1680px` and `--page-gutter: clamp(16px, 2.2vw, 32px)` using `.vault-container` and `VaultDock`.
- **Do** use `TitleCard` for every 16:9 movie/show grid item across Library, Watchlist, Recommended, and Similar views.
- **Do** assign every circular media overlay control to its exact `MediaControlButton` tier (`primary` for Play, `glass` for Watchlist/Watched, `ghost` for Mute/Expand/Close).
- **Do** keep `prefers-reduced-motion: reduce` overrides complete for every transform, shimmer, and ambient animation.
- **Do** keep transient chrome mounted (with `pointer-events-none`, `aria-hidden`, `tabIndex={-1}`) or presence-wrapped so hover, scroll, and state exits fade out smoothly instead of hard-cutting.
- **Do** use Lucide icons and canonical media spec glyphs instead of explanatory sentences.

### Don't:
- **Don't** place status badges, watched checkmarks, or rating pills on top of `TitleCard` artwork.
- **Don't** add decorative brand colors, bright gray card fills, or marketing copy anywhere in Vault chrome.
- **Don't** introduce custom top bars or alternate widths on individual routes—extend `VaultDock` slots instead.
- **Don't** fabricate ratings, placeholder titles, or fallback release metadata when upstream APIs return nothing.
