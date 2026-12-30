"use client";

import { useEffect } from "react";
import { AnimatePresence, m } from "motion/react";
import {
  ArrowLeft,
  ArrowRight,
  ArrowUpRight,
  Check,
  Copy,
  ExternalLink,
  Link2,
  LoaderCircle,
  LogOut,
  RefreshCw,
  Unlink,
} from "lucide-react";
import { feedback } from "../lib/feedback";
import type { Connection, Provider } from "../lib/queries";
import { useCopyFeedback } from "../lib/useCopyFeedback";
import { ProviderLogo } from "../ui/BrandLogos";

const REAUTH_REQUIRED_STATUS = "REAUTHORIZATION_REQUIRED";

export interface DevicePrompt {
  providerLabel: string;
  userCode: string;
  verificationUrl: string;
}

export interface ProviderOption {
  id: Provider["id"];
  label: string;
  logoUrl: string;
}

export interface ManagedAccount {
  id: string;
  provider: Provider["id"];
  providerLabel: string;
  logoUrl?: string;
  accountName: string;
  status: Connection["status"];
  accountUrl?: string | null;
}

/** Isolated device-code step: auto-copy and clipboard timers mount ONLY while a device code is active. */
export function DeviceAuthStep({ device, sound }: { device: DevicePrompt; sound: boolean }) {
  const codeCopy = useCopyFeedback();
  const linkCopy = useCopyFeedback();

  const { copy: copyCodeText } = codeCopy;
  useEffect(() => {
    void copyCodeText(device.userCode);
  }, [device.userCode, copyCodeText]);

  return (
    <m.div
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
        data-copied={codeCopy.copied || undefined}
        onClick={() => {
          feedback(sound, "open");
          void codeCopy.copy(device.userCode);
        }}
        title="Copy code"
        aria-label={`Copy code ${device.userCode}`}
      >
        <span>{device.userCode}</span>
        <span className="vault-connect-copy-icon" aria-hidden="true">
          {codeCopy.copied ? <Check size={13} /> : <Copy size={13} />}
        </span>
      </button>

      <div className="vault-split">
        <a
          className="vault-split-main"
          href={device.verificationUrl}
          target="_blank"
          rel="noreferrer"
          onClick={() => {
            feedback(sound, "open");
            void codeCopy.copy(device.userCode);
          }}
        >
          <span>Authorize</span>
          <ExternalLink size={12} aria-hidden="true" />
        </a>
        <button
          type="button"
          className="vault-split-cap"
          data-copied={linkCopy.copied || undefined}
          aria-label={linkCopy.copied ? "Copied link" : "Copy authorization link"}
          title={linkCopy.copied ? "Copied link" : "Copy authorization link"}
          onClick={() => {
            feedback(sound, "open");
            void linkCopy.copy(device.verificationUrl);
          }}
        >
          {linkCopy.copied ? (
            <Check size={14} aria-hidden="true" />
          ) : (
            <Link2 size={14} aria-hidden="true" />
          )}
        </button>
      </div>

      <p className="m-0 text-center text-[11.5px] text-white/55" role="status">
        {codeCopy.copied ? "Code copied · waiting for approval…" : "Waiting for approval…"}
      </p>
    </m.div>
  );
}

/** Pure presentational list of connected accounts + available providers. */
function ProviderListStage({
  sound,
  providers,
  connectedAccounts,
  disconnectingId,
  pending,
  onStart,
  onReconnectAccount,
  onDisconnectAccount,
}: {
  sound: boolean;
  providers: ProviderOption[];
  connectedAccounts: ManagedAccount[];
  disconnectingId?: string | null;
  pending: boolean;
  onStart: (providerId: Provider["id"]) => void;
  onReconnectAccount?: (account: ManagedAccount) => void;
  onDisconnectAccount?: (account: ManagedAccount) => void;
}) {
  return (
    <m.div
      key="providers"
      initial={{ opacity: 0, y: 6 }}
      animate={{ opacity: 1, y: 0 }}
      exit={{ opacity: 0, y: -6 }}
      transition={{ duration: 0.18, ease: "easeOut" }}
      className="vault-connect-stage"
    >
      {connectedAccounts.length > 0 && (
        <>
          <div className="flex w-full flex-col gap-1.5">
            {connectedAccounts.map((acc) => {
              const stale = acc.status === REAUTH_REQUIRED_STATUS;
              const isDisconnecting = disconnectingId === acc.id;
              return (
                <div
                  key={acc.id}
                  className={`vault-account-row px-2.5 py-2 ${isDisconnecting ? "opacity-55" : ""}`}
                >
                  <span className="vault-account-info">
                    <ProviderLogo logoUrl={acc.logoUrl} label={acc.providerLabel} size={16} />
                    <span
                      className="vault-account-name"
                      title={`${acc.providerLabel} · ${acc.accountName}`}
                    >
                      {acc.accountName}
                    </span>
                    {stale && !isDisconnecting && (
                      <span className="vault-attention-dot" title="Reconnection required" />
                    )}
                  </span>
                  <span className="vault-account-actions">
                    {acc.accountUrl && !isDisconnecting && (
                      <a
                        href={acc.accountUrl}
                        target="_blank"
                        rel="noreferrer"
                        className="vault-account-action"
                        aria-label={`Open ${acc.providerLabel} profile`}
                        title={`Open ${acc.providerLabel} profile`}
                        onClick={() => feedback(sound, "open")}
                      >
                        <ArrowUpRight size={13} aria-hidden="true" />
                      </a>
                    )}
                    {stale && onReconnectAccount && !isDisconnecting && (
                      <button
                        type="button"
                        className="vault-account-action"
                        aria-label={`Reconnect ${acc.accountName}`}
                        title={`Reconnect ${acc.accountName}`}
                        onClick={() => {
                          feedback(sound, "open");
                          onReconnectAccount(acc);
                        }}
                      >
                        <RefreshCw size={13} aria-hidden="true" />
                      </button>
                    )}
                    {onDisconnectAccount && (
                      <button
                        type="button"
                        className="vault-account-unlink"
                        disabled={isDisconnecting}
                        aria-label={
                          isDisconnecting
                            ? `Disconnecting ${acc.accountName}…`
                            : `Disconnect ${acc.accountName}`
                        }
                        title={
                          isDisconnecting
                            ? `Disconnecting ${acc.accountName}…`
                            : `Disconnect ${acc.accountName}`
                        }
                        onClick={() => {
                          feedback(sound, "close");
                          onDisconnectAccount(acc);
                        }}
                      >
                        {isDisconnecting ? (
                          <LoaderCircle
                            size={13}
                            className="motion-safe:animate-spin"
                            aria-hidden="true"
                          />
                        ) : (
                          <Unlink size={13} aria-hidden="true" />
                        )}
                      </button>
                    )}
                  </span>
                </div>
              );
            })}
          </div>
          <hr className="vault-menu-sep w-full" />
        </>
      )}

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
    </m.div>
  );
}

/** Shared Vault centered card surface composing `DeviceAuthStep` and `ProviderListStage`. */
export function ConnectGate({
  sound,
  title = "Connect",
  providers,
  connectedAccounts = [],
  disconnectingId,
  device,
  pending = false,
  error,
  onStart,
  onReconnectAccount,
  onDisconnectAccount,
  onCancel,
  onBack,
  onSignOut,
}: {
  sound: boolean;
  title?: string;
  providers: ProviderOption[];
  connectedAccounts?: ManagedAccount[];
  disconnectingId?: string | null;
  device?: DevicePrompt;
  pending?: boolean;
  error?: string;
  onStart: (providerId: Provider["id"]) => void;
  onReconnectAccount?: (account: ManagedAccount) => void;
  onDisconnectAccount?: (account: ManagedAccount) => void;
  onCancel: () => void;
  onBack?: () => void;
  onSignOut?: () => void;
}) {
  const waiting = Boolean(device || pending);

  return (
    <main className="vault-gate">
      <div className="vault-gate-glow" aria-hidden="true" />
      <div className="vault-connect-frame">
        {waiting && <div className="vault-connect-aura" aria-hidden="true" />}
        <section className="vault-connect-surface" aria-label={title}>
          <header className="vault-connect-header">
            <div className="vault-connect-slot">
              {(device || onBack) && (
                <button
                  type="button"
                  className="vault-connect-icon"
                  aria-label={device ? "Cancel" : "Back"}
                  title={device ? "Cancel" : "Back"}
                  onClick={() => {
                    feedback(sound, "close");
                    if (device) {
                      onCancel();
                    } else {
                      onBack?.();
                    }
                  }}
                >
                  <ArrowLeft size={14} aria-hidden="true" />
                </button>
              )}
            </div>

            <h1 className="vault-connect-title">{device ? device.providerLabel : title}</h1>

            <div className="vault-connect-slot vault-connect-slot-end">
              {waiting ? (
                <span className="sr-only" role="status">
                  Waiting for approval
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
                <DeviceAuthStep device={device} sound={sound} />
              ) : (
                <ProviderListStage
                  sound={sound}
                  providers={providers}
                  connectedAccounts={connectedAccounts}
                  disconnectingId={disconnectingId}
                  pending={pending}
                  onStart={onStart}
                  onReconnectAccount={onReconnectAccount}
                  onDisconnectAccount={onDisconnectAccount}
                />
              )}
            </AnimatePresence>
          </div>

          {error && (
            <p className="vault-gate-error mt-1" role="alert">
              {error}
            </p>
          )}
        </section>
      </div>
    </main>
  );
}
