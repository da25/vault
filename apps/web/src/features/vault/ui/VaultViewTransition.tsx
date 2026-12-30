"use client";

import { ViewTransition, type ViewTransitionProps } from "react";

/**
 * Wrapper around React 19.3's native `<ViewTransition>`.
 * Keeps `<ViewTransition>` mounted even when `name` is omitted so toggling `name`
 * never unmounts/remounts the wrapped subtree (e.g. hero trailer or scroll sentinels).
 */
export function VaultViewTransition({
  name,
  default: defaultClass = "none",
  enter,
  exit,
  share = "vault-hero-morph",
  update,
  children,
}: ViewTransitionProps) {
  return (
    <ViewTransition
      name={name}
      default={defaultClass}
      enter={enter}
      exit={exit}
      share={name ? share : "none"}
      update={update}
    >
      {children}
    </ViewTransition>
  );
}

/**
 * Route-level `<ViewTransition>` wrapper for page content beneath the pinned `VaultDock`.
 * Uses `default="none"` so in-page filter/sort/search state updates never trigger page transitions,
 * while route navigations crossfade (or directionally slide on `/library` ↔ `/watchlist`).
 */
export function VaultPageTransition({ children }: { children: React.ReactNode }) {
  return (
    <ViewTransition
      name="vault-page"
      default="none"
      enter="vault-page-transition"
      exit="vault-page-transition"
      share="vault-page-transition"
    >
      {children}
    </ViewTransition>
  );
}
