"use client";

import { useState } from "react";
import { useRouter } from "next/navigation";
import { useDeleteConnection } from "@/lib/api/vault";
import { feedback } from "../lib/feedback";
import { DockRightControls } from "../shell/DockRightControls";
import { DockBackButton, VaultDock } from "../shell/ShelfControls";
import { useVaultShell } from "../shell/VaultShellContext";
import { ConfirmDialog } from "../ui/ConfirmDialog";
import { GateStatus } from "../ui/GateStatus";
import { ConnectFlow } from "./ConnectFlow";
import type { ManagedAccount } from "./ConnectGate";

/** `/accounts` route view: centered account management & provider connection card. */
export function AccountsPage() {
  const router = useRouter();
  const {
    sound,
    allAccounts,
    isConnectionsPending,
    connectionsError,
    refetchConnections,
    refreshConnections,
    onSignOut,
    signOutError,
  } = useVaultShell();
  const [pendingDisconnect, setPendingDisconnect] = useState<ManagedAccount | null>(null);

  const disconnect = useDeleteConnection({
    mutation: {
      onSuccess: () => refreshConnections(),
    },
  });

  if (isConnectionsPending) {
    return <GateStatus loading label="Loading accounts" />;
  }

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

  const hasConnections = allAccounts.length > 0;

  return (
    <div className="vault-app">
      {hasConnections && <VaultDock left={<DockBackButton />} right={<DockRightControls />} />}
      <ConnectFlow
        sound={sound}
        title={hasConnections ? "Accounts" : "Connect"}
        connectedAccounts={allAccounts}
        externalError={
          (disconnect.error instanceof Error ? disconnect.error.message : undefined) ??
          signOutError ??
          undefined
        }
        onConnected={(startedSyncs) => {
          void refreshConnections(startedSyncs).then(() => {
            if (!hasConnections) {
              router.push("/");
            }
          });
        }}
        onDisconnectAccount={setPendingDisconnect}
        onBack={hasConnections ? () => router.push("/") : undefined}
        onSignOut={!hasConnections ? onSignOut : undefined}
      />

      <ConfirmDialog
        open={pendingDisconnect !== null}
        title={
          pendingDisconnect
            ? `Disconnect ${pendingDisconnect.providerLabel} (${pendingDisconnect.accountName})?`
            : "Disconnect account?"
        }
        description="You can reconnect this account anytime."
        confirmLabel="Disconnect"
        onConfirm={() => {
          feedback(sound, "close");
          if (pendingDisconnect) {
            disconnect.mutate({ id: pendingDisconnect.id });
          }
          setPendingDisconnect(null);
        }}
        onCancel={() => {
          feedback(sound, "close");
          setPendingDisconnect(null);
        }}
      />
    </div>
  );
}
