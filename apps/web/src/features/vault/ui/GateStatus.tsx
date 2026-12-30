"use client";

import { VaultGateStage } from "../shell/VaultGateStage";

/** Full-viewport centered Letterbox loading or error-retry gate used by route boundaries. */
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
    return <VaultGateStage mode="loading" label={label} />;
  }

  return <VaultGateStage mode="error" error={error} onRetry={onRetry} />;
}
