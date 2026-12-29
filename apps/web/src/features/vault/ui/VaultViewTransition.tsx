"use client";

import * as React from "react";

interface NativeViewTransitionProps {
  name?: string;
  children?: React.ReactNode;
}

const NativeViewTransition = (
  React as unknown as {
    ViewTransition?: React.ComponentType<NativeViewTransitionProps>;
  }
).ViewTransition;

/** Progressive-enhancement wrapper around React 19's native `<ViewTransition>`. */
export function VaultViewTransition({ name, children }: NativeViewTransitionProps) {
  if (!NativeViewTransition || !name) {
    return <>{children}</>;
  }
  return <NativeViewTransition name={name}>{children}</NativeViewTransition>;
}
