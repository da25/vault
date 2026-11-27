"use client";

import { useEffect, useState } from "react";
import { useMutation } from "@tanstack/react-query";
import { api, requireSuccess, unwrap } from "@/lib/client";
import type { DeviceAuthorization } from "../lib/queries";
import { ConnectGate } from "./ConnectGate";

export function ConnectFlow({
  sound,
  onConnected,
  onBack,
  onSignOut,
}: {
  sound: boolean;
  onConnected: () => void;
  onBack?: () => void;
  onSignOut?: () => void;
}) {
  const [device, setDevice] = useState<DeviceAuthorization>();
  const [deadline, setDeadline] = useState(0);
  const [problem, setProblem] = useState<string>();

  const start = useMutation({
    mutationFn: async () => unwrap(await api.POST("/api/connections/real-debrid/authorizations")),
    onSuccess: (result) => {
      setProblem(undefined);
      setDevice(result);
      const parsed = Date.parse(result.expiresAt);
      setDeadline(Number.isFinite(parsed) ? parsed : Date.now() + 10 * 60_000);
    },
  });

  const cancel = useMutation({
    mutationFn: async (id: string) =>
      requireSuccess(
        await api.DELETE("/api/connections/real-debrid/authorizations/{id}", {
          params: { path: { id } },
        }),
      ),
  });

  useEffect(() => {
    if (!device) return;
    const controller = new AbortController();
    const defaultDelay = Math.max(1, device.interval) * 1000;
    let timer: number;

    const poll = async () => {
      if (Date.now() >= deadline) {
        setProblem("Code expired. Start again.");
        setDevice(undefined);
        return;
      }
      let nextDelay = defaultDelay;
      try {
        const result = await api.POST("/api/connections/real-debrid/authorizations/{id}/complete", {
          params: { path: { id: device.id } },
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
          setDevice(undefined);
          return;
        } else {
          requireSuccess(result);
          void api.POST("/api/sync").catch(() => {});
          onConnected();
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
  }, [device, deadline, onConnected]);

  const errorMessage =
    problem ??
    (start.error instanceof Error ? start.error.message : undefined) ??
    (cancel.error instanceof Error ? cancel.error.message : undefined);

  return (
    <ConnectGate
      sound={sound}
      pending={start.isPending || cancel.isPending}
      error={errorMessage}
      device={
        device
          ? {
              providerLabel: "Real-Debrid",
              userCode: device.userCode,
              verificationUrl: device.verificationUrl,
            }
          : undefined
      }
      onStart={() => {
        setProblem(undefined);
        start.mutate();
      }}
      onCancel={() => {
        if (device) {
          cancel.mutate(device.id);
        }
        setDevice(undefined);
      }}
      onBack={onBack}
      onSignOut={onSignOut}
    />
  );
}
