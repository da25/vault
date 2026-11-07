"use client";

import { RequestError } from "@/features/RequestError";
import { useEffect, useState } from "react";
import { useMutation } from "@tanstack/react-query";
import { api, requireSuccess, unwrap } from "@/lib/client";
import type { components } from "@/lib/schema";

type DeviceAttempt = components["schemas"]["DeviceAttempt"];

export function ConnectView({ onConnected, onBack }: { onConnected: () => void; onBack?: () => void }) {
  const [device, setDevice] = useState<DeviceAttempt>();
  const [problem, setProblem] = useState<Error | string>();
  const [deadline, setDeadline] = useState(0);
  const start = useMutation({
    mutationFn: async () => unwrap(await api.POST("/api/auth/device")),
    onSuccess: (result) => {
      setProblem(undefined);
      setDevice(result);
      setDeadline(Date.now() + result.expires_in * 1000);
    },
  });
  const cancel = useMutation({
    mutationFn: async (attempt: string) => requireSuccess(await api.DELETE("/api/auth/device", { body: { attempt } })),
    onSettled: onConnected,
  });

  useEffect(() => {
    if (!device) return;
    const controller = new AbortController();
    const delay = device.interval * 1000;
    let timer: ReturnType<typeof setTimeout>;

    const poll = async () => {
      if (Date.now() >= deadline) {
        setProblem("The code expired. Start a new connection.");
        setDevice(undefined);
        return;
      }
      try {
        const result = unwrap(await api.POST("/api/auth/device/poll", {
          body: { attempt: device.attempt },
          signal: controller.signal,
        }));
        if (controller.signal.aborted) return;
        if (result === "connected") {
          onConnected();
          return;
        }
        if (result === "expired") {
          setProblem("The code expired. Start a new connection.");
          setDevice(undefined);
          return;
        }
        setProblem(undefined);
      } catch (error) {
        if (controller.signal.aborted) return;
        setProblem(error instanceof Error ? error : "Could not check the connection");
      }
      timer = setTimeout(poll, Math.max(0, Math.min(delay, deadline - Date.now())));
    };

    timer = setTimeout(poll, Math.min(delay, device.expires_in * 1000));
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
          <p className="font-mono text-3xl tracking-widest">{device.user_code}</p>
          <a className="action primary" href={device.verification_url} target="_blank" rel="noreferrer">Open Real-Debrid ↗</a>
          <p role="status" className="muted">Waiting for approval…</p>
          <button className="action" onClick={() => { cancel.mutate(device.attempt); setDevice(undefined); }}>Cancel</button>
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
      {failure && <RequestError className="error mt-5" error={failure} />}
    </main>
  );
}
