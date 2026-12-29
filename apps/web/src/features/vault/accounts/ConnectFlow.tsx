"use client";

import { useEffect, useEffectEvent, useState } from "react";
import { VaultError, vaultFetchWithResponse } from "@/lib/http";
import {
  createSync,
  getCompleteConnectionAuthorizationUrl,
  useCancelConnectionAuthorization,
  useCreateConnectionAuthorization,
  useListProviders,
} from "@/lib/api/vault";
import type { ConnectionAuthorization, Provider, Sync } from "@/lib/api/vault.schemas";
import { ConnectGate, type ManagedAccount, type ProviderOption } from "./ConnectGate";

const PROVIDERS_STALE_TIME_MS = 5 * 60_000;
const DEFAULT_AUTH_TTL_MS = 10 * 60_000;
const PENDING_AUTH_STATUS = "PENDING";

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
  const [authorization, setAuthorization] = useState<ConnectionAuthorization>();
  const [deadline, setDeadline] = useState(0);
  const [problem, setProblem] = useState<string>();

  const providers = useListProviders({
    query: {
      staleTime: PROVIDERS_STALE_TIME_MS,
      select: (res) => res.items,
    },
  });
  const providerOptions = (providers.data ?? [])
    .filter((p) => !capability || p.capabilities.includes(capability))
    .map(toProviderOption);

  const start = useCreateConnectionAuthorization({
    mutation: {
      onSuccess: (result) => {
        setProblem(undefined);
        setAuthorization(result);
        const parsed = Date.parse(result.expiresAt);
        setDeadline(Number.isFinite(parsed) ? parsed : Date.now() + DEFAULT_AUTH_TTL_MS);
      },
    },
  });

  const cancel = useCancelConnectionAuthorization();
  const activeAuthProvider = authorization
    ? (providers.data ?? []).find((p) => p.id === authorization.provider)
    : undefined;
  const supportsInventory =
    activeAuthProvider?.capabilities.includes("INVENTORY") ??
    authorization?.provider === "real_debrid";

  const notifyConnected = useEffectEvent((startedSyncs?: Sync[]) => {
    setAuthorization(undefined);
    onConnected(startedSyncs);
  });

  useEffect(() => {
    if (!authorization || authorization.status !== PENDING_AUTH_STATUS) return;
    const controller = new AbortController();
    const defaultDelay = Math.max(1, authorization.flow.pollIntervalSeconds) * 1000;
    let timer: number;

    const poll = async () => {
      if (Date.now() >= deadline) {
        setProblem("Code expired. Start again.");
        setAuthorization(undefined);
        return;
      }
      let nextDelay = defaultDelay;
      try {
        const result = await vaultFetchWithResponse<ConnectionAuthorization>(
          getCompleteConnectionAuthorizationUrl(authorization.id),
          {
            method: "POST",
            signal: controller.signal,
          },
        );
        if (controller.signal.aborted) return;

        if (result.response.status === 202) {
          const retryAfter = Number(result.response.headers.get("Retry-After"));
          if (Number.isFinite(retryAfter) && retryAfter > 0) {
            nextDelay = retryAfter * 1000;
          }
          setProblem(undefined);
        } else {
          const completed = result.data;
          let startedSyncs: Sync[] | undefined;
          if (completed.status === "COMPLETED" && supportsInventory) {
            try {
              const syncRes = await createSync(
                { connectionIds: [completed.connectionId] },
                { signal: controller.signal },
              );
              startedSyncs = syncRes.items;
            } catch {
              // Sync start is best-effort; LibraryView will still load the connection.
            }
          }
          if (!controller.signal.aborted) {
            notifyConnected(startedSyncs);
          }
          return;
        }
      } catch (err) {
        if (controller.signal.aborted) return;
        if (err instanceof VaultError && err.status === 410) {
          setProblem("Code expired. Start again.");
          setAuthorization(undefined);
          return;
        }
        setProblem(err instanceof Error ? err.message : "Could not check authorization.");
      }
      timer = window.setTimeout(poll, Math.max(0, Math.min(nextDelay, deadline - Date.now())));
    };

    timer = window.setTimeout(poll, Math.max(0, Math.min(defaultDelay, deadline - Date.now())));
    return () => {
      controller.abort();
      window.clearTimeout(timer);
    };
  }, [authorization, deadline, supportsInventory]);

  const errorMessage =
    problem ??
    externalError ??
    (start.error instanceof Error ? start.error.message : undefined) ??
    (cancel.error instanceof Error ? cancel.error.message : undefined) ??
    (providers.error instanceof Error ? providers.error.message : undefined);

  const flow = authorization?.status === PENDING_AUTH_STATUS ? authorization.flow : undefined;
  const providerLabel =
    (providers.data ?? []).find((p) => p.id === authorization?.provider)?.displayName ??
    authorization?.provider ??
    "Provider";

  return (
    <ConnectGate
      sound={sound}
      title={title}
      providers={providerOptions}
      connectedAccounts={connectedAccounts}
      disconnectingId={disconnectingId}
      pending={start.isPending || cancel.isPending || providers.isPending}
      error={errorMessage}
      device={
        flow
          ? {
              providerLabel,
              userCode: flow.userCode,
              verificationUrl: flow.verificationUrl,
            }
          : undefined
      }
      onStart={(nextProviderId) => {
        setProblem(undefined);
        start.mutate({
          data: {
            provider: nextProviderId,
            connectionId: null,
          },
        });
      }}
      onReconnectAccount={(account) => {
        setProblem(undefined);
        start.mutate({
          data: {
            provider: account.provider,
            connectionId: account.id,
          },
        });
      }}
      onDisconnectAccount={onDisconnectAccount}
      onCancel={() => {
        if (authorization) {
          cancel.mutate({ id: authorization.id });
        }
        setAuthorization(undefined);
        setProblem(undefined);
      }}
      onBack={onBack}
      onSignOut={onSignOut}
    />
  );
}
