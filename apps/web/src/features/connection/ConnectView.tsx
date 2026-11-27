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
          // Immediately trigger a fresh sync for every newly linked connection (1st or Nth).
          void api.POST("/api/sync").catch(() => {});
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
    <main className="vault-gate">
      <h1 className="vault-gate-title">Real Debrid Vault</h1>
      {device ? (
        <>
          <p className="vault-gate-copy">Open Real-Debrid and enter this code.</p>
          <p className="vault-gate-code">{device.userCode}</p>
          <div className="mt-1 flex items-center gap-2.5">
            <a className="sym-play-primary" href={device.verificationUrl} target="_blank" rel="noreferrer">
              Open Real-Debrid ↗
            </a>
            <button
              type="button"
              className="sym-pill"
              onClick={() => { cancel.mutate(device.id); setDevice(undefined); }}
            >
              Cancel
            </button>
          </div>
          <p role="status" className="vault-gate-copy">Waiting for approval…</p>
        </>
      ) : (
        <>
          <p className="vault-gate-copy">
            Connect your Real-Debrid account to browse your library, watch trailers, and play directly.
          </p>
          <div className="mt-1 flex items-center gap-2.5">
            <button
              type="button"
              className="sym-play-primary"
              disabled={start.isPending || cancel.isPending}
              onClick={() => { setProblem(undefined); start.mutate(); }}
            >
              {start.isPending ? "Requesting code…" : "Connect Real-Debrid"}
            </button>
            {onBack && (
              <button type="button" className="sym-pill" onClick={onBack}>Back</button>
            )}
            {onSignOut && !onBack && (
              <button type="button" className="sym-pill" onClick={onSignOut}>Sign out</button>
            )}
          </div>
        </>
      )}
      {failure && <RequestError className="vault-gate-error" error={failure} />}
    </main>
  );
}
