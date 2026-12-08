"use client";

import { useEffect, useMemo, useState } from "react";
import { useMutation, useQuery } from "@tanstack/react-query";
import { api, requireSuccess, unwrap } from "@/lib/client";
import { providersQuery, type ConnectionAuthorization, type Provider, type Sync } from "../lib/queries";
import { ConnectGate, type ProviderOption } from "./ConnectGate";

function toProviderOption(provider: Provider): ProviderOption {
  return {
    id: provider.id,
    label: provider.displayName,
    logoUrl: provider.logoUrl,
  };
}

export function ConnectFlow({
  sound,
  reconnectConnectionId,
  onConnected,
  onBack,
  onSignOut,
}: {
  sound: boolean;
  reconnectConnectionId?: string;
  onConnected: (startedSyncs?: Sync[]) => void;
  onBack?: () => void;
  onSignOut?: () => void;
}) {
  const [authorization, setAuthorization] = useState<ConnectionAuthorization>();
  const [deadline, setDeadline] = useState(0);
  const [problem, setProblem] = useState<string>();

  const providers = useQuery(providersQuery(true));
  const providerOptions = useMemo(
    () => (providers.data ?? []).map(toProviderOption),
    [providers.data],
  );

  const start = useMutation({
    mutationFn: async (providerId: string) =>
      unwrap(
        await api.POST("/api/connection-authorizations", {
          body: {
            provider: providerId as Provider["id"],
            connectionId: reconnectConnectionId ?? null,
          },
        }),
      ),
    onSuccess: (result) => {
      setProblem(undefined);
      setAuthorization(result);
      const parsed = Date.parse(result.expiresAt);
      setDeadline(Number.isFinite(parsed) ? parsed : Date.now() + 10 * 60_000);
    },
  });

  const cancel = useMutation({
    mutationFn: async (id: string) =>
      requireSuccess(
        await api.DELETE("/api/connection-authorizations/{id}", {
          params: { path: { id } },
        }),
      ),
  });

  useEffect(() => {
    if (!authorization || authorization.status !== "PENDING") return;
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
        const result = await api.POST("/api/connection-authorizations/{id}/complete", {
          params: { path: { id: authorization.id } },
          signal: controller.signal,
        });
        if (controller.signal.aborted) return;

        if (result.response.status === 202) {
          const retryAfter = Number(result.response.headers.get("Retry-After"));
          if (Number.isFinite(retryAfter) && retryAfter > 0) {
            nextDelay = retryAfter * 1000;
          }
          setProblem(undefined);
        } else if (result.response.status === 410) {
          setProblem("Code expired. Start again.");
          setAuthorization(undefined);
          return;
        } else {
          const completed = unwrap(result);
          let startedSyncs: Sync[] | undefined;
          if (completed.status === "COMPLETED") {
            try {
              const syncRes = await api.POST("/api/syncs", {
                body: { connectionIds: [completed.connectionId] },
                signal: controller.signal,
              });
              startedSyncs = unwrap(syncRes).items;
            } catch {
              // Sync start is best-effort; VaultShelf will still load the connection.
            }
          }
          if (!controller.signal.aborted) {
            onConnected(startedSyncs);
          }
          return;
        }
      } catch (err) {
        if (controller.signal.aborted) return;
        setProblem(err instanceof Error ? err.message : "Could not check authorization.");
      }
      timer = window.setTimeout(poll, Math.max(0, Math.min(nextDelay, deadline - Date.now())));
    };

    timer = window.setTimeout(poll, Math.max(0, Math.min(defaultDelay, deadline - Date.now())));
    return () => {
      controller.abort();
      window.clearTimeout(timer);
    };
  }, [authorization, deadline, onConnected]);

  const errorMessage =
    problem ??
    (start.error instanceof Error ? start.error.message : undefined) ??
    (cancel.error instanceof Error ? cancel.error.message : undefined) ??
    (providers.error instanceof Error ? providers.error.message : undefined);

  const flow = authorization?.status === "PENDING" ? authorization.flow : undefined;
  const providerLabel =
    providerOptions.find((p) => p.id === authorization?.provider)?.label ??
    authorization?.provider ??
    "Provider";

  return (
    <ConnectGate
      sound={sound}
      providers={providerOptions}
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
      onStart={(providerId) => {
        setProblem(undefined);
        start.mutate(providerId);
      }}
      onCancel={() => {
        if (authorization) {
          cancel.mutate(authorization.id);
        }
        setAuthorization(undefined);
      }}
      onBack={onBack}
      onSignOut={onSignOut}
    />
  );
}
