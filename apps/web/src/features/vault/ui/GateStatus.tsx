"use client";

import { LoaderCircle } from "lucide-react";

/** Full-viewport centered loading or error-retry gate used by in-app route boundaries. */
export function GateStatus({
  loading,
  label = "Opening Vault",
  error,
  onRetry,
}: {
  loading?: boolean;
  label?: string;
  error?: string | null;
  onRetry?: () => void;
}) {
  if (loading) {
    return (
      <div className="vault-app">
        <main className="vault-gate" role="status" aria-label={label}>
          <LoaderCircle
            size={18}
            className="text-zinc-500 motion-safe:animate-spin [animation-duration:1.8s]"
            aria-hidden="true"
          />
        </main>
      </div>
    );
  }

  return (
    <div className="vault-app">
      <main className="vault-gate">
        <div className="vault-gate-card">
          <p className="vault-gate-error" role="alert">
            {error ?? "Could not connect to Vault."}
          </p>
          {onRetry && (
            <button type="button" className="sym-pill" onClick={onRetry}>
              Retry
            </button>
          )}
        </div>
      </main>
    </div>
  );
}
