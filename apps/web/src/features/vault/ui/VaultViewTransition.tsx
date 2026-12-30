"use client";

import * as React from "react";

type ViewTransitionClass = string | Record<string, string>;

interface NativeViewTransitionProps {
  name?: string;
  default?: ViewTransitionClass;
  enter?: ViewTransitionClass;
  exit?: ViewTransitionClass;
  share?: ViewTransitionClass;
  update?: ViewTransitionClass;
  children?: React.ReactNode;
}

const NativeViewTransition = (
  React as unknown as {
    ViewTransition?: React.ComponentType<NativeViewTransitionProps>;
  }
).ViewTransition;

/**
 * Progressive-enhancement wrapper around React 19's native `<ViewTransition>`.
 * Keeps `<NativeViewTransition>` mounted even when `name` is omitted so toggling `name`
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
}: NativeViewTransitionProps) {
  if (!NativeViewTransition) {
    return <>{children}</>;
  }
  return (
    <NativeViewTransition
      name={name}
      default={defaultClass}
      enter={enter}
      exit={exit}
      share={name ? share : "none"}
      update={update}
    >
      {children}
    </NativeViewTransition>
  );
}

/**
 * Route-level `<ViewTransition>` wrapper for page content beneath the pinned `VaultDock`.
 * Uses `default="none"` so in-page filter/sort/search state updates never trigger page transitions,
 * while route navigations crossfade (or directionally slide on `/library` ↔ `/watchlist`).
 */
export function VaultPageTransition({ children }: { children: React.ReactNode }) {
  if (!NativeViewTransition) {
    return <>{children}</>;
  }
  return (
    <NativeViewTransition
      name="vault-page"
      default="none"
      enter="vault-page-transition"
      exit="vault-page-transition"
      share="vault-page-transition"
    >
      {children}
    </NativeViewTransition>
  );
}
