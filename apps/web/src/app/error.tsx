"use client";

import { useState } from "react";
import { Check, Copy, RefreshCw } from "lucide-react";
import { formatErrorDiagnostics } from "@/lib/http";

const COPY_FEEDBACK_MS = 1_800;

export default function AppError({
  error,
  reset,
}: {
  error: Error & { digest?: string };
  reset: () => void;
}) {
  const [copied, setCopied] = useState(false);
  const diagnostics = [
    formatErrorDiagnostics(error),
    error.digest ? `Digest ${error.digest}` : null,
  ]
    .filter(Boolean)
    .join(" · ");

  async function copyDiagnostics() {
    try {
      await navigator.clipboard.writeText(`${error.message || "Unexpected error"}\n${diagnostics}`);
      setCopied(true);
      window.setTimeout(() => setCopied(false), COPY_FEEDBACK_MS);
    } catch {
      // Clipboard unavailable.
    }
  }

  return (
    <main className="grid min-h-screen place-items-center bg-[#09090b] px-6 text-white">
      <div className="flex max-w-md flex-col items-center gap-4 text-center">
        <h1 className="text-lg font-medium tracking-tight">Something went wrong</h1>
        <p className="text-sm text-white/60">
          {error.message || "An unexpected error occurred while rendering Vault."}
        </p>
        <div className="flex items-center gap-2">
          <button
            type="button"
            onClick={reset}
            className="inline-flex items-center gap-1.5 rounded-full bg-white px-4 py-1.5 text-xs font-medium text-black transition-opacity hover:opacity-90"
          >
            <RefreshCw size={12} aria-hidden="true" />
            <span>Try again</span>
          </button>
          <button
            type="button"
            onClick={() => void copyDiagnostics()}
            className="inline-flex items-center gap-1.5 rounded-full border border-white/15 px-3 py-1.5 text-xs text-white/75 transition-colors hover:border-white/30 hover:text-white"
          >
            {copied ? (
              <Check size={12} aria-hidden="true" />
            ) : (
              <Copy size={12} aria-hidden="true" />
            )}
            <span>{copied ? "Copied" : "Copy info"}</span>
          </button>
        </div>
        <p className="font-mono text-[11px] text-white/35">{diagnostics}</p>
      </div>
    </main>
  );
}
