"use client";

import type { Provider, Sync } from "@/lib/api/vault.schemas";
import { ConnectGate, type ManagedAccount, type ProviderOption } from "./ConnectGate";
import { useProviderAuthorization } from "./useProviderAuthorization";

function toProviderOption(provider: Provider): ProviderOption {
  return {
    id: provider.id,
    label: provider.displayName,
    logoUrl: provider.logoUrl,
  };
}

export function ConnectFlow({
  sound,
  title,
  capability,
  connectedAccounts,
  disconnectingId,
  externalError,
  onConnected,
  onDisconnectAccount,
  onBack,
  onSignOut,
}: {
  sound: boolean;
  title?: string;
  capability?: Provider["capabilities"][number];
  connectedAccounts?: ManagedAccount[];
  disconnectingId?: string | null;
  externalError?: string;
  onConnected: (startedSyncs?: Sync[]) => void;
  onDisconnectAccount?: (account: ManagedAccount) => void;
  onBack?: () => void;
  onSignOut?: () => void;
}) {
  const auth = useProviderAuthorization({ capability, onConnected });
  const providerOptions = auth.providers.map(toProviderOption);

  return (
    <ConnectGate
      sound={sound}
      title={title}
      providers={providerOptions}
      connectedAccounts={connectedAccounts}
      disconnectingId={disconnectingId}
      pending={auth.isPending}
      error={auth.error ?? externalError}
      device={auth.device}
      onStart={auth.startConnect}
      onReconnectAccount={auth.startReconnect}
      onDisconnectAccount={onDisconnectAccount}
      onCancel={auth.cancelAuth}
      onBack={onBack}
      onSignOut={onSignOut}
    />
  );
}
