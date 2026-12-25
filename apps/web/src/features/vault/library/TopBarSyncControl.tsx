"use client";

import { useState } from "react";
import { AnimatePresence, motion } from "motion/react";
import { ArrowDownToLine, Check, LoaderCircle, RefreshCw, Square } from "lucide-react";
import { feedback } from "../lib/feedback";
import type { ConnectedAccount } from "../lib/useVaultConnections";
import { ProviderLogo } from "../ui/BrandLogos";
import { PopoverSheet } from "../ui/PopoverSheet";

export type SyncPhase = "idle" | "syncing" | "ready";

const MS_PER_MINUTE = 60_000;
const MINUTES_PER_HOUR = 60;
const HOURS_PER_DAY = 24;
const REAUTH_REQUIRED_STATUS = "REAUTHORIZATION_REQUIRED";

function formatLastSynced(iso?: string | null): string {
  if (!iso) return "Never";
  const ms = Date.now() - Date.parse(iso);
  if (!Number.isFinite(ms) || ms < 0) return "Just now";
  const mins = Math.floor(ms / MS_PER_MINUTE);
  if (mins < 1) return "Just now";
  if (mins < MINUTES_PER_HOUR) return `${mins}m ago`;
  const hrs = Math.floor(mins / MINUTES_PER_HOUR);
  if (hrs < HOURS_PER_DAY) return `${hrs}h ago`;
  return `${Math.floor(hrs / HOURS_PER_DAY)}d ago`;
}

/** 3-state wordless sync button: 1-click refresh when ready; multi-select popover otherwise. */
export function TopBarSyncControl({
  syncPhase,
  sound,
  accounts,
  runningConnectionIds,
  onSyncTrigger,
  onSyncStop,
  onPullNew,
  onReconnectAccount,
}: {
  syncPhase: SyncPhase;
  sound: boolean;
  accounts: ConnectedAccount[];
  runningConnectionIds: string[];
  onSyncTrigger: (connectionIds: string[]) => void;
  onSyncStop: (connectionId?: string) => void;
  onPullNew: () => void;
  onReconnectAccount: (id: string) => void;
}) {
  const [popoverOpen, setPopoverOpen] = useState(false);
  const activeAccounts = accounts.filter((a) => a.status === "ACTIVE");
  const [pickedIds, setPickedIds] = useState<string[]>(() => activeAccounts.map((a) => a.id));
  const isReady = syncPhase === "ready";
  const isSyncing = syncPhase === "syncing";

  if (isReady) {
    return (
      <motion.button
        type="button"
        whileTap={{ scale: 0.94 }}
        className="dock-icon-btn vault-sync-btn"
        data-phase="ready"
        aria-label="Refresh library with new updates"
        title="Updates ready — click to refresh"
        onClick={() => {
          feedback(sound, "open");
          onPullNew();
        }}
      >
        <ArrowDownToLine size={14} aria-hidden="true" />
      </motion.button>
    );
  }

  const effectivePicked = pickedIds.filter((id) => activeAccounts.some((a) => a.id === id));
  const syncButtonLabel =
    effectivePicked.length === 0
      ? "Sync"
      : effectivePicked.length === activeAccounts.length
        ? "Sync all"
        : `Sync ${effectivePicked.length}/${activeAccounts.length}`;

  return (
    <PopoverSheet
      open={popoverOpen}
      onOpenChange={(next) => {
        feedback(sound, next ? "open" : "close");
        if (next) {
          setPickedIds(activeAccounts.map((a) => a.id));
        }
        setPopoverOpen(next);
      }}
      triggerClassName="dock-icon-btn vault-sync-btn"
      triggerAriaLabel="Choose connections to sync"
      triggerTitle="Sync connections"
      trigger={
        <AnimatePresence mode="wait" initial={false}>
          {isSyncing ? (
            <motion.span
              key="spin"
              initial={{ opacity: 0, scale: 0.85 }}
              animate={{ opacity: 1, scale: 1 }}
              exit={{ opacity: 0, scale: 0.85 }}
              transition={{ duration: 0.12, ease: "easeOut" }}
              className="grid place-items-center"
            >
              <LoaderCircle
                size={14}
                className="motion-safe:animate-spin [animation-duration:1.8s]"
                aria-hidden="true"
              />
            </motion.span>
          ) : (
            <motion.span
              key="idle"
              initial={{ opacity: 0, scale: 0.85 }}
              animate={{ opacity: 1, scale: 1 }}
              exit={{ opacity: 0, scale: 0.85 }}
              transition={{ duration: 0.12, ease: "easeOut" }}
              className="grid place-items-center"
            >
              <RefreshCw size={13} aria-hidden="true" />
            </motion.span>
          )}
        </AnimatePresence>
      }
    >
      <button
        type="button"
        className="sym-play-primary w-full justify-center"
        disabled={effectivePicked.length === 0}
        onClick={() => {
          feedback(sound, "open");
          setPopoverOpen(false);
          onSyncTrigger(effectivePicked);
        }}
      >
        <RefreshCw size={12} aria-hidden="true" />
        <span>{syncButtonLabel}</span>
      </button>
      <hr className="vault-menu-sep" />
      {accounts.map((acc) => {
        const stale = acc.status === REAUTH_REQUIRED_STATUS;
        const running = runningConnectionIds.includes(acc.id);
        const checked = !stale && effectivePicked.includes(acc.id);
        return (
          <div key={acc.id} className="vault-account-row">
            <button
              type="button"
              className="vault-menu-row flex-1"
              disabled={stale}
              aria-pressed={checked}
              onClick={() => {
                feedback(sound, "open");
                setPickedIds((prev) =>
                  prev.includes(acc.id) ? prev.filter((id) => id !== acc.id) : [...prev, acc.id],
                );
              }}
            >
              <span className="vault-menu-row-main min-w-0">
                <ProviderLogo logoUrl={acc.logoUrl} label={acc.providerLabel} size={14} />
                <span className="truncate">{acc.accountName}</span>
                {stale ? (
                  <span className="vault-attention-dot" title="Reconnection required" />
                ) : running ? (
                  <LoaderCircle
                    size={11}
                    className="shrink-0 text-white/60 motion-safe:animate-spin [animation-duration:1.8s]"
                    aria-label="Syncing"
                  />
                ) : (
                  <span className="text-[10.5px] text-white/40">
                    {formatLastSynced(acc.lastSyncedAt)}
                  </span>
                )}
              </span>
              {checked && <Check size={13} className="shrink-0" aria-hidden="true" />}
            </button>
            {running && (
              <button
                type="button"
                className="vault-account-unlink"
                aria-label={`Cancel sync for ${acc.accountName}`}
                title={`Cancel sync for ${acc.accountName}`}
                onClick={() => {
                  feedback(sound, "close");
                  onSyncStop(acc.id);
                }}
              >
                <Square size={10} fill="currentColor" aria-hidden="true" />
              </button>
            )}
            {stale && (
              <button
                type="button"
                className="vault-account-unlink"
                aria-label={`Reconnect ${acc.accountName}`}
                title={`Reconnect ${acc.accountName}`}
                onClick={() => {
                  feedback(sound, "open");
                  setPopoverOpen(false);
                  onReconnectAccount(acc.id);
                }}
              >
                <RefreshCw size={12} aria-hidden="true" />
              </button>
            )}
          </div>
        );
      })}
    </PopoverSheet>
  );
}
