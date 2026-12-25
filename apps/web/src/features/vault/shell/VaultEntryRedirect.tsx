"use client";

import { useEffect } from "react";
import { useRouter } from "next/navigation";
import { GateStatus } from "../ui/GateStatus";
import { useVaultShell } from "./VaultShellContext";

/**
 * Smart `/` entry redirector:
 * - No connected accounts -> `/accounts`
 * - Has any Debrid (`INVENTORY`) account -> `/library`
 * - Only Watchlist (`WATCHLIST`) account -> `/watchlist`
 */
export function VaultEntryRedirect() {
  const router = useRouter();
  const {
    allAccounts,
    debridAccounts,
    isConnectionsPending,
    connectionsError,
    refetchConnections,
  } = useVaultShell();

  useEffect(() => {
    if (isConnectionsPending || connectionsError) return;
    if (allAccounts.length === 0) {
      router.replace("/accounts");
    } else if (debridAccounts.length > 0) {
      router.replace("/library");
    } else {
      router.replace("/watchlist");
    }
  }, [isConnectionsPending, connectionsError, allAccounts.length, debridAccounts.length, router]);

  if (connectionsError) {
    return (
      <GateStatus
        error={
          connectionsError instanceof Error ? connectionsError.message : "Could not load accounts."
        }
        onRetry={refetchConnections}
      />
    );
  }

  return <GateStatus loading label="Opening Vault" />;
}
