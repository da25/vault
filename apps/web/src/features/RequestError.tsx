"use client";

import { useState, type ReactNode } from "react";
import { VaultError } from "@/lib/client";

export function RequestError({ error, className, children }: {
  error: Error | string;
  className?: string;
  children?: ReactNode;
}) {
  const [copiedId, setCopiedId] = useState<string>();
  const [copyFailedId, setCopyFailedId] = useState<string>();
  const requestId = error instanceof VaultError ? error.requestId : undefined;
  const build = error instanceof VaultError ? error.build : undefined;

  async function copyReference(id: string) {
    try {
      await navigator.clipboard.writeText(build ? `Request ${id}\nBuild ${build}` : `Request ${id}`);
      setCopiedId(id);
      setCopyFailedId(undefined);
    } catch {
      setCopyFailedId(id);
    }
  }

  return (
    <p className={className} role="alert">
      {typeof error === "string" ? error : error.message}{" "}
      {children}
      {requestId && (
        <>
          {" "}<button className="entry-chip" type="button" onClick={() => void copyReference(requestId)}>
            {copiedId === requestId ? "Copied" : `Copy request ID ${requestId}`}
          </button>
          {copyFailedId === requestId && <span> Request ID <code>{requestId}</code></span>}
        </>
      )}
    </p>
  );
}
