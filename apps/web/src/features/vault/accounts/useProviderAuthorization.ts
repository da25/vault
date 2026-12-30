"use client";

import { useEffect, useEffectEvent, useState } from "react";
import { useQueryClient } from "@tanstack/react-query";
import { VaultError, vaultFetchWithResponse } from "@/lib/http";
import {
  createSync,
  getCompleteConnectionAuthorizationUrl,
  useCancelConnectionAuthorization,
  useCreateConnectionAuthorization,
  useListProviders,
} from "@/lib/api/vault";
import type { ConnectionAuthorization, Provider, Sync } from "@/lib/api/vault.schemas";
import { watchlistInfiniteQueryOptions } from "../lib/watchlist";
import type { DevicePrompt, ManagedAccount } from "./ConnectGate";

const PROVIDERS_STALE_TIME_MS = 5 * 60_000;
const DEFAULT_AUTH_TTL_MS = 10 * 60_000;
const PENDING_AUTH_STATUS = "PENDING";

export interface ActiveDevicePrompt extends DevicePrompt {
  providerId: Provider["id"];
  logoUrl?: string;
  targetAccountName?: string;
}

export interface PendingAuthTarget {
  providerId: Provider["id"];
  providerLabel: string;
  logoUrl?: string;
  accountName?: string;
}

/**
 * Shared device-code authorization lifecycle for both inline shelf gates (`ConnectFlow`)
 * and the `/accounts` pairing modal (`AccountsPage`).
 */
export function useProviderAuthorization({
  capability,
  onConnected,
}: {
  capability?: Provider["capabilities"][number];
  onConnected: (startedSyncs?: Sync[]) => void;
}) {
  const queryClient = useQueryClient();
  const [authorization, setAuthorization] = useState<ConnectionAuthorization>();
  const [deadline, setDeadline] = useState(0);
  const [problem, setProblem] = useState<string>();
  const [target, setTarget] = useState<PendingAuthTarget | null>(null);

  const providersQuery = useListProviders({
    query: {
      staleTime: PROVIDERS_STALE_TIME_MS,
      select: (res) => res.items,
    },
  });

  const allProviders = providersQuery.data ?? [];
  const filteredProviders = allProviders.filter(
    (p) => !capability || p.capabilities.includes(capability),
  );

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
    ? allProviders.find((p) => p.id === authorization.provider)
    : undefined;
  const supportsInventory =
    activeAuthProvider?.capabilities.includes("INVENTORY") ??
    authorization?.provider === "real_debrid";
  const supportsWatchlist =
    activeAuthProvider?.capabilities.includes("WATCHLIST") ?? authorization?.provider === "simkl";

  const notifyConnected = useEffectEvent((startedSyncs?: Sync[]) => {
    setAuthorization(undefined);
    setTarget(null);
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
          if (completed.status === "COMPLETED" && supportsWatchlist) {
            // Non-blocking pre-warm: triggers initial Simkl sync on Cloud Run and populates
            // the browser's Watchlist cache so opening /watchlist renders immediately.
            void queryClient.prefetchInfiniteQuery({
              ...watchlistInfiniteQueryOptions({ sort: "RELEASED", search: "" }),
              staleTime: 0,
            });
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
  }, [authorization, deadline, queryClient, supportsInventory, supportsWatchlist]);

  const error =
    problem ??
    (start.error instanceof Error ? start.error.message : undefined) ??
    (cancel.error instanceof Error ? cancel.error.message : undefined) ??
    (providersQuery.error instanceof Error ? providersQuery.error.message : undefined);

  const flow = authorization?.status === PENDING_AUTH_STATUS ? authorization.flow : undefined;
  const providerLabel = activeAuthProvider?.displayName ?? authorization?.provider ?? "Provider";

  const device: ActiveDevicePrompt | undefined = flow
    ? {
        providerId: authorization!.provider,
        providerLabel,
        logoUrl: activeAuthProvider?.logoUrl,
        userCode: flow.userCode,
        verificationUrl: flow.verificationUrl,
        targetAccountName: target?.accountName,
      }
    : undefined;

  function startConnect(providerId: Provider["id"]) {
    const provider = allProviders.find((p) => p.id === providerId);
    setProblem(undefined);
    setTarget({
      providerId,
      providerLabel: provider?.displayName ?? providerId,
      logoUrl: provider?.logoUrl,
    });
    start.mutate({
      data: {
        provider: providerId,
        connectionId: null,
      },
    });
  }

  function startReconnect(
    account: Pick<ManagedAccount, "id" | "provider" | "providerLabel" | "logoUrl" | "accountName">,
  ) {
    setProblem(undefined);
    setTarget({
      providerId: account.provider,
      providerLabel: account.providerLabel,
      logoUrl: account.logoUrl,
      accountName: account.accountName,
    });
    start.mutate({
      data: {
        provider: account.provider,
        connectionId: account.id,
      },
    });
  }

  function cancelAuth() {
    if (authorization) {
      cancel.mutate({ id: authorization.id });
    }
    setAuthorization(undefined);
    setTarget(null);
    setProblem(undefined);
    start.reset();
  }

  return {
    providers: filteredProviders,
    allProviders,
    device,
    target,
    isStarting: start.isPending,
    isPending: start.isPending || cancel.isPending || providersQuery.isPending,
    error,
    startConnect,
    startReconnect,
    cancelAuth,
  };
}
