"use client";

import { useState } from "react";
import { AnimatePresence, motion } from "motion/react";
import { ArrowLeft, ArrowRight, Check, Copy, ExternalLink, LoaderCircle, LogOut } from "lucide-react";
import { feedback } from "../lib/feedback";

export interface DevicePrompt {
  providerLabel: string;
  userCode: string;
  verificationUrl: string;
}

export interface ProviderOption {
  id: string;
  badge: string;
  label: string;
}

const DEFAULT_PROVIDERS: ProviderOption[] = [
  { id: "real_debrid", badge: "RD", label: "Real-Debrid" },
];

export function ConnectGate({
  sound,
  providers = DEFAULT_PROVIDERS,
  device,
  pending = false,
  error,
  onStart,
  onCancel,
  onBack,
  onSignOut,
}: {
  sound: boolean;
  providers?: ProviderOption[];
  device?: DevicePrompt;
  pending?: boolean;
  error?: string;
  onStart: (providerId: string) => void;
  onCancel: () => void;
  onBack?: () => void;
  onSignOut?: () => void;
}) {
  const [copied, setCopied] = useState(false);

  const copyCode = () => {
    if (!device) return;
    void navigator.clipboard?.writeText(device.userCode);
    setCopied(true);
    window.setTimeout(() => setCopied(false), 1800);
  };

  const handleBack = () => {
    feedback(sound, "close");
    if (device) {
      onCancel();
    } else {
      onBack?.();
    }
  };

  return (
    <main className="next-gate">
      <div className="next-gate-glow" aria-hidden="true" />
      <section className="next-connect-surface" aria-label="Connect account">
        <header className="next-connect-header">
          <div className="next-connect-slot">
            {(device || onBack) && (
              <button
                type="button"
                className="next-connect-icon"
                aria-label={device ? "Cancel" : "Back"}
                title={device ? "Cancel" : "Back"}
                onClick={handleBack}
              >
                <ArrowLeft size={14} aria-hidden="true" />
              </button>
            )}
          </div>

          <h1 className="next-connect-title">{device ? device.providerLabel : "Connect"}</h1>

          <div className="next-connect-slot next-connect-slot-end">
            {device || pending ? (
              <span className="next-connect-spinner" role="status" aria-label="Waiting for approval">
                <LoaderCircle size={14} className="motion-safe:animate-spin [animation-duration:1.8s]" aria-hidden="true" />
              </span>
            ) : !onBack && onSignOut ? (
              <button
                type="button"
                className="next-connect-icon"
                aria-label="Sign out"
                title="Sign out"
                onClick={() => {
                  feedback(sound, "close");
                  onSignOut();
                }}
              >
                <LogOut size={13} aria-hidden="true" />
              </button>
            ) : null}
          </div>
        </header>

        <div className="next-connect-body">
          <AnimatePresence mode="wait" initial={false}>
            {device ? (
              <motion.div
                key="device"
                initial={{ opacity: 0, y: 6 }}
                animate={{ opacity: 1, y: 0 }}
                exit={{ opacity: 0, y: -6 }}
                transition={{ duration: 0.18, ease: "easeOut" }}
                className="next-connect-stage"
              >
                <button
                  type="button"
                  className="next-connect-code"
                  onClick={() => {
                    feedback(sound, "open");
                    copyCode();
                  }}
                  title="Copy code"
                  aria-label={`Copy code ${device.userCode}`}
                >
                  <span>{device.userCode}</span>
                  <span className="next-connect-copy-icon" aria-hidden="true">
                    {copied ? <Check size={13} className="text-white" /> : <Copy size={13} />}
                  </span>
                </button>

                <a
                  className="sym-play-primary next-connect-primary"
                  href={device.verificationUrl}
                  target="_blank"
                  rel="noreferrer"
                  onClick={() => {
                    feedback(sound, "open");
                    copyCode();
                  }}
                >
                  <span>{copied ? "Copied · Authorize" : "Authorize"}</span>
                  <ExternalLink size={12} aria-hidden="true" />
                </a>
              </motion.div>
            ) : (
              <motion.div
                key="providers"
                initial={{ opacity: 0, y: 6 }}
                animate={{ opacity: 1, y: 0 }}
                exit={{ opacity: 0, y: -6 }}
                transition={{ duration: 0.18, ease: "easeOut" }}
                className="next-connect-stage"
              >
                {providers.map((provider) => (
                  <button
                    key={provider.id}
                    type="button"
                    className="next-provider-row"
                    disabled={pending}
                    onClick={() => {
                      feedback(sound, "open");
                      onStart(provider.id);
                    }}
                  >
                    <span className="next-provider-row-main">
                      <span className="next-provider-badge">{provider.badge}</span>
                      <span>{provider.label}</span>
                    </span>
                    <ArrowRight size={13} className="next-provider-arrow" aria-hidden="true" />
                  </button>
                ))}
              </motion.div>
            )}
          </AnimatePresence>
        </div>

        {error && (
          <p className="next-gate-error mt-1" role="alert">
            {error}
          </p>
        )}
      </section>
    </main>
  );
}
