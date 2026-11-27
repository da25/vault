"use client";

import { RequestError } from "@/features/RequestError";
import { useEffect, useState } from "react";
import { useMutation } from "@tanstack/react-query";
import { api, requireSuccess, unwrap } from "@/lib/client";
import type { components } from "@/lib/schema";

type DeviceAuthorization = components["schemas"]["DeviceAuthorization"];

export function ConnectView({ onConnected, onBack, onSignOut }: {
  onConnected: () => void;
  onBack?: () => void;
  onSignOut?: () => void;
}) {
  const [device, setDevice] = useState<DeviceAuthorization>();
  const [problem, setProblem] = useState<Error | string>();
  const [deadline, setDeadline] = useState(0);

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
    mutationFn: async (id: string) => requireSuccess(await api.DELETE("/api/connections/real-debrid/authorizations/{id}", {
      params: { path: { id } },
    })),
  });

  useEffect(() => {
    if (!device) return;
    const controller = new AbortController();
    const defaultDelay = Math.max(1, device.interval) * 1000;
    let timer: ReturnType<typeof setTimeout>;

    const poll = async () => {
      if (Date.now() >= deadline) {
        setProblem("The code expired. Start a new connection.");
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
          setProblem("The code expired. Start a new connection.");
          setDevice(undefined);
          return;
        } else {
          requireSuccess(result);
          onConnected();
          return;
        }
      } catch (error) {
        if (controller.signal.aborted) return;
        setProblem(error instanceof Error ? error : "Could not check the connection");
      }
      timer = setTimeout(poll, Math.max(0, Math.min(nextDelay, deadline - Date.now())));
    };

    timer = setTimeout(poll, Math.max(0, Math.min(defaultDelay, deadline - Date.now())));
    return () => {
      controller.abort();
      clearTimeout(timer);
    };
  }, [device, deadline, onConnected]);

  const failure = problem || start.error || cancel.error;

  return (
    <main className="mx-auto grid min-h-dvh max-w-lg place-content-center px-6 text-center">
      <p className="eyebrow">Personal media library</p>
      <h1 className="mt-3 text-4xl font-semibold tracking-tight">Real Debrid Vault</h1>
      {device ? (
        <div className="mt-8 space-y-5">
          <p>Open Real-Debrid and enter this code.</p>
          <p className="font-mono text-3xl tracking-widest">{device.userCode}</p>
          <a className="action primary" href={device.verificationUrl} target="_blank" rel="noreferrer">Open Real-Debrid ↗</a>
          <p role="status" className="muted">Waiting for approval…</p>
          <button className="action" onClick={() => { cancel.mutate(device.id); setDevice(undefined); }}>Cancel</button>
        </div>
      ) : (
        <div className="mt-7 space-y-5">
          <p className="muted">Connect your account to browse your media, watch trailers, and play your debrid entries.</p>
          <button className="action primary" disabled={start.isPending || cancel.isPending} onClick={() => { setProblem(undefined); start.mutate(); }}>
            {start.isPending ? "Requesting a code…" : "Connect Real-Debrid"}
          </button>
        </div>
      )}
      {onBack && !device && <button className="action mt-5" onClick={onBack}>Back to library</button>}
      {onSignOut && !onBack && !device && <button className="action mt-5" onClick={onSignOut}>Sign out</button>}
      {failure && <RequestError className="error mt-5" error={failure} />}
    </main>
  );
}
