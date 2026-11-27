"use client";

import type { ReactNode } from "react";

export function RequestError({ error, className, children }: {
  error: Error | string;
  className?: string;
  children?: ReactNode;
}) {
  return (
    <p className={className} role="alert">
      {typeof error === "string" ? error : error.message}
      {children ? <> {children}</> : null}
    </p>
  );
}
