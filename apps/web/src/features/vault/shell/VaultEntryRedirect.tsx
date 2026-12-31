"use client";

import { useEffect } from "react";
import { useRouter } from "next/navigation";
import { useVaultShell } from "./VaultShellContext";
import { VaultGateStage } from "./VaultGateStage";

export function VaultEntryRedirect() {
  const router = useRouter();
  const {
    watchlistAccount,
    inventoryAccounts,
    isConnectionsPending,
    connectionsError,
    refetchConnections,
  } = useVaultShell();

  useEffect(() => {
    if (isConnectionsPending || connectionsError) return;
    router.replace(
      inventoryAccounts.length > 0 ? "/library" : watchlistAccount ? "/watchlist" : "/account",
    );
  }, [isConnectionsPending, connectionsError, watchlistAccount, inventoryAccounts.length, router]);

  if (connectionsError) {
    return (
      <VaultGateStage
        mode="error"
        error={
          connectionsError instanceof Error ? connectionsError.message : "Could not load accounts."
        }
        onRetry={refetchConnections}
      />
    );
  }

  return <VaultGateStage mode="loading" label="Opening Vault" />;
}
