"use client";

import { useEffect, useId, useRef } from "react";
import { LoaderCircle, X } from "lucide-react";
import { feedback } from "../lib/feedback";
import { ProviderLogo } from "../ui/BrandLogos";
import { DeviceAuthStep } from "./ConnectGate";
import type { ActiveDevicePrompt, PendingAuthTarget } from "./useProviderAuthorization";

/**
 * Focused frosted pairing modal for `/accounts`.
 * Uses native `<dialog>` for top-layer focus trapping, Escape dismissal, and `@starting-style` motion.
 */
export function PairingDialog({
  open,
  sound,
  device,
  target,
  starting,
  error,
  onClose,
}: {
  open: boolean;
  sound: boolean;
  device?: ActiveDevicePrompt;
  target: PendingAuthTarget | null;
  starting: boolean;
  error?: string;
  onClose: () => void;
}) {
  const dialogRef = useRef<HTMLDialogElement>(null);
  const titleId = useId();

  useEffect(() => {
    const dialog = dialogRef.current;
    if (!dialog) return;
    if (open && !dialog.open) {
      dialog.showModal();
    } else if (!open && dialog.open) {
      dialog.close();
    }
  }, [open]);

  const providerLabel = device?.providerLabel ?? target?.providerLabel ?? "Provider";
  const logoUrl = device?.logoUrl ?? target?.logoUrl;
  const targetAccountName = device?.targetAccountName ?? target?.accountName;
  const title = targetAccountName ? `Reconnect ${providerLabel}` : `Connect ${providerLabel}`;

  return (
    // oxlint-disable-next-line jsx-a11y/click-events-have-key-events, jsx-a11y/no-noninteractive-element-interactions -- native <dialog> handles Escape via onClose
    <dialog
      ref={dialogRef}
      aria-labelledby={titleId}
      className="vault-dialog !w-[min(92vw,380px)] !gap-5 !p-5"
      onClick={(event) => {
        if (event.target === event.currentTarget) {
          feedback(sound, "close");
          onClose();
        }
      }}
      onCancel={(event) => {
        event.preventDefault();
        feedback(sound, "close");
        onClose();
      }}
    >
      <header className="flex items-center justify-between gap-3">
        <div className="flex min-w-0 items-center gap-2.5">
          <span className="grid h-8 w-8 shrink-0 place-items-center rounded-lg border border-white/[0.08] bg-white/[0.03]">
            <ProviderLogo logoUrl={logoUrl} label={providerLabel} size={16} />
          </span>
          <div className="flex min-w-0 items-center gap-2">
            <h2
              id={titleId}
              className="truncate text-[15px] font-semibold tracking-[-0.015em] text-white"
            >
              {title}
            </h2>
            {targetAccountName && (
              <span className="shrink-0 rounded-full border border-white/[0.08] bg-white/[0.03] px-2 py-0.5 font-mono text-[11px] text-white/55">
                #{targetAccountName}
              </span>
            )}
          </div>
        </div>
        <button
          type="button"
          className="dock-icon-btn shrink-0"
          aria-label="Cancel pairing"
          onClick={() => {
            feedback(sound, "close");
            onClose();
          }}
        >
          <X size={14} aria-hidden="true" />
        </button>
      </header>

      <div className="flex min-h-[132px] flex-col justify-center">
        {device ? (
          <DeviceAuthStep device={device} sound={sound} />
        ) : starting ? (
          <div className="flex flex-col items-center justify-center gap-2.5 py-6 text-[13px] text-white/55">
            <LoaderCircle
              size={18}
              className="motion-safe:animate-spin text-white/70"
              aria-hidden="true"
            />
            <span>Requesting authorization code…</span>
          </div>
        ) : null}
      </div>

      {error && (
        <p className="vault-gate-error !m-0" role="alert">
          {error}
        </p>
      )}
    </dialog>
  );
}
