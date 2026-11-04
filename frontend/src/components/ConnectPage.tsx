"use client";

import { useCallback, useEffect, useRef, useState } from "react";
import { disconnectRD, initiateRDConnect, pollRDStatus } from "@/lib/api";
import type { ConnectionStatus, DeviceCodeResponse } from "@/types/movies";

interface ConnectPageProps {
  onConnected: (status: ConnectionStatus) => void;
}

type Step = "idle" | "loading" | "code_shown" | "polling" | "error";

export function ConnectPage({ onConnected }: ConnectPageProps) {
  const [step, setStep]     = useState<Step>("idle");
  const [device, setDevice] = useState<DeviceCodeResponse | null>(null);
  const [error, setError]   = useState<string | null>(null);
  const pollRef             = useRef<ReturnType<typeof setInterval> | null>(null);

  const stopPolling = useCallback(() => {
    if (pollRef.current) { clearInterval(pollRef.current); pollRef.current = null; }
  }, []);

  const connect = useCallback(async () => {
    setStep("loading");
    setError(null);
    try {
      const data = await initiateRDConnect();
      setDevice(data);
      setStep("code_shown");

      // Start polling every `interval` seconds
      pollRef.current = setInterval(async () => {
        try {
          const res = await pollRDStatus(data.device_code);
          if (res.status === "connected" && res.connection) {
            stopPolling();
            onConnected(res.connection);
          } else if (res.status === "expired") {
            stopPolling();
            setStep("error");
            setError("Code expired — please try again.");
          }
        } catch {
          // Network blip — keep polling
        }
      }, (data.interval ?? 5) * 1000);

    } catch (e) {
      setStep("error");
      setError(e instanceof Error ? e.message : "Failed to connect");
    }
  }, [onConnected, stopPolling]);

  useEffect(() => () => stopPolling(), [stopPolling]);

  return (
    <div className="min-h-screen bg-[#0a0a0a] flex items-center justify-center">
      <div className="max-w-sm w-full px-8 text-center space-y-8">

        {/* Wordmark */}
        <div className="space-y-1">
          <h1 className="text-[13px] font-medium tracking-[0.18em] uppercase text-zinc-400">
            Real Debrid Vault
          </h1>
          <p className="text-[12px] text-zinc-700">
            Connect your Real-Debrid account to browse your library
          </p>
        </div>

        {/* State: idle or error */}
        {(step === "idle" || step === "error") && (
          <div className="space-y-4">
            {error && (
              <p className="text-[12px] text-red-400">{error}</p>
            )}
            <button
              onClick={connect}
              className="w-full py-2.5 rounded-md bg-zinc-100 text-zinc-900 text-[13px] font-medium hover:bg-white transition-colors"
            >
              Connect Real-Debrid
            </button>
          </div>
        )}

        {/* State: loading */}
        {step === "loading" && (
          <p className="text-[12px] text-zinc-600 animate-pulse">Connecting…</p>
        )}

        {/* State: code shown + polling */}
        {(step === "code_shown" || step === "polling") && device && (
          <div className="space-y-6">
            <div className="space-y-2">
              <p className="text-[11px] text-zinc-600 uppercase tracking-wider">
                Go to
              </p>
              <a
                href={device.verification_url}
                target="_blank"
                rel="noopener noreferrer"
                className="text-zinc-300 text-[14px] underline underline-offset-2"
              >
                real-debrid.com/device
              </a>
              <p className="text-[11px] text-zinc-600 uppercase tracking-wider pt-2">
                Enter code
              </p>
              <div className="inline-block px-6 py-3 rounded-lg bg-zinc-900 border border-zinc-800">
                <span className="font-mono text-[28px] font-light tracking-[0.3em] text-zinc-100">
                  {device.user_code}
                </span>
              </div>
            </div>

            <p className="text-[11px] text-zinc-700 animate-pulse">
              Waiting for approval…
            </p>

            {/* Direct link as an alternative */}
            <a
              href={device.direct_verification_url}
              target="_blank"
              rel="noopener noreferrer"
              className="block text-[11px] text-zinc-700 hover:text-zinc-500 transition-colors"
            >
              Or open direct link ↗
            </a>
          </div>
        )}

      </div>
    </div>
  );
}
