"use client";

import { useEffect, useRef, useState } from "react";
import { AnimatePresence, motion } from "motion/react";
import {
  ArrowLeft,
  ArrowRight,
  Check,
  Copy,
  ExternalLink,
  LoaderCircle,
  LogOut,
} from "lucide-react";
import { feedback } from "../lib/feedback";
import { ProviderLogo } from "./BrandLogos";

const COPY_FEEDBACK_MS = 1_800;

export interface DevicePrompt {
  providerLabel: string;
  userCode: string;
  verificationUrl: string;
}

export interface ProviderOption {
  id: string;
  label: string;
  logoUrl: string;
}

export function ConnectGate({
  sound,
  providers,
  device,
  pending = false,
  error,
  onStart,
  onCancel,
  onBack,
  onSignOut,
}: {
  sound: boolean;
  providers: ProviderOption[];
  device?: DevicePrompt;
  pending?: boolean;
  error?: string;
  onStart: (providerId: string) => void;
  onCancel: () => void;
  onBack?: () => void;
  onSignOut?: () => void;
}) {
  const [copied, setCopied] = useState(false);
  const copyTimer = useRef<number | null>(null);
  const userCode = device?.userCode;

  useEffect(() => {
    return () => {
      if (copyTimer.current !== null) window.clearTimeout(copyTimer.current);
    };
  }, []);

  useEffect(() => {
    if (!userCode || !navigator.clipboard?.writeText) return;
    let cancelled = false;
    void navigator.clipboard
      .writeText(userCode)
      .then(() => {
        if (cancelled) return;
        setCopied(true);
        if (copyTimer.current !== null) window.clearTimeout(copyTimer.current);
        copyTimer.current = window.setTimeout(() => setCopied(false), COPY_FEEDBACK_MS);
      })
      .catch(() => {
        // Browser may deny clipboard writes after an async round-trip; manual copy/Authorize remains available.
      });
    return () => {
      cancelled = true;
    };
  }, [userCode]);

  const copyCode = () => {
    if (!userCode || !navigator.clipboard?.writeText) return;
    void navigator.clipboard
      .writeText(userCode)
      .then(() => {
        setCopied(true);
        if (copyTimer.current !== null) window.clearTimeout(copyTimer.current);
        copyTimer.current = window.setTimeout(() => setCopied(false), COPY_FEEDBACK_MS);
      })
      .catch(() => {
        // Clipboard unavailable.
      });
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
    <main className="vault-gate">
      <div className="vault-gate-glow" aria-hidden="true" />
      <section className="vault-connect-surface" aria-label="Connect account">
        <header className="vault-connect-header">
          <div className="vault-connect-slot">
            {(device || onBack) && (
              <button
                type="button"
                className="vault-connect-icon"
                aria-label={device ? "Cancel" : "Back"}
                title={device ? "Cancel" : "Back"}
                onClick={handleBack}
              >
                <ArrowLeft size={14} aria-hidden="true" />
              </button>
            )}
          </div>

          <h1 className="vault-connect-title">{device ? device.providerLabel : "Connect"}</h1>

          <div className="vault-connect-slot vault-connect-slot-end">
            {device || pending ? (
              <span
                className="vault-connect-spinner"
                role="status"
                aria-label="Waiting for approval"
              >
                <LoaderCircle
                  size={14}
                  className="motion-safe:animate-spin [animation-duration:1.8s]"
                  aria-hidden="true"
                />
              </span>
            ) : !onBack && onSignOut ? (
              <button
                type="button"
                className="vault-connect-icon"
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

        <div className="vault-connect-body">
          <AnimatePresence mode="wait" initial={false}>
            {device ? (
              <motion.div
                key="device"
                initial={{ opacity: 0, y: 6 }}
                animate={{ opacity: 1, y: 0 }}
                exit={{ opacity: 0, y: -6 }}
                transition={{ duration: 0.18, ease: "easeOut" }}
                className="vault-connect-stage"
              >
                <button
                  type="button"
                  className="vault-connect-code"
                  onClick={() => {
                    feedback(sound, "open");
                    copyCode();
                  }}
                  title="Copy code"
                  aria-label={`Copy code ${device.userCode}`}
                >
                  <span>{device.userCode}</span>
                  <span className="vault-connect-copy-icon" aria-hidden="true">
                    {copied ? <Check size={13} className="text-white" /> : <Copy size={13} />}
                  </span>
                </button>

                <a
                  className="sym-play-primary vault-connect-primary"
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
                className="vault-connect-stage"
              >
                {providers.map((provider) => (
                  <button
                    key={provider.id}
                    type="button"
                    className="vault-provider-row"
                    disabled={pending}
                    onClick={() => {
                      feedback(sound, "open");
                      onStart(provider.id);
                    }}
                  >
                    <span className="vault-provider-row-main">
                      <ProviderLogo logoUrl={provider.logoUrl} label={provider.label} size={18} />
                      <span>{provider.label}</span>
                    </span>
                    <ArrowRight size={13} className="vault-provider-arrow" aria-hidden="true" />
                  </button>
                ))}
              </motion.div>
            )}
          </AnimatePresence>
        </div>

        {error && (
          <p className="vault-gate-error mt-1" role="alert">
            {error}
          </p>
        )}
      </section>
    </main>
  );
}
