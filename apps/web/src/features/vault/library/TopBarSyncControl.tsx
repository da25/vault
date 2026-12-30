"use client";

import { useState } from "react";
import { AnimatePresence, m } from "motion/react";
import { ArrowDownToLine, ArrowUpRight, LoaderCircle, RefreshCw, Square } from "lucide-react";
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

/**
 * Wordless dock sync control:
 * - Ready: 1-click refresh.
 * - Single active idle account: 1-click direct sync (no popover).
 * - Syncing, multi-account, or expired: quiet dark-glass direct-action popover.
 */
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
  const isReady = syncPhase === "ready";
  const isSyncing = syncPhase === "syncing";

  if (isReady) {
    return (
      <m.button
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
      </m.button>
    );
  }

  const singleIdleAccount =
    !isSyncing && accounts.length === 1 && activeAccounts.length === 1
      ? activeAccounts[0]
      : undefined;

  if (singleIdleAccount) {
    const lastSynced = formatLastSynced(singleIdleAccount.lastSyncedAt);
    return (
      <m.button
        type="button"
        whileTap={{ scale: 0.94 }}
        className="dock-icon-btn vault-sync-btn"
        aria-label={`Sync library (${lastSynced})`}
        title={`Sync · ${lastSynced}`}
        onClick={() => {
          feedback(sound, "open");
          onSyncTrigger([singleIdleAccount.id]);
        }}
      >
        <RefreshCw size={13} aria-hidden="true" />
      </m.button>
    );
  }

  const runningSet = new Set(runningConnectionIds);
  const idleActiveIds = activeAccounts.filter((a) => !runningSet.has(a.id)).map((a) => a.id);
  const showSyncAll = activeAccounts.length > 1;

  return (
    <PopoverSheet
      open={popoverOpen}
      align="start"
      onOpenChange={(next) => {
        feedback(sound, next ? "open" : "close");
        setPopoverOpen(next);
      }}
      triggerClassName="dock-icon-btn vault-sync-btn"
      triggerAriaLabel={
        isSyncing ? "Syncing library — click to manage" : "Sync connected library accounts"
      }
      triggerTitle={isSyncing ? "Syncing library…" : "Sync library"}
      trigger={
        <AnimatePresence mode="wait" initial={false}>
          {isSyncing ? (
            <m.span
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
            </m.span>
          ) : (
            <m.span
              key="idle"
              initial={{ opacity: 0, scale: 0.85 }}
              animate={{ opacity: 1, scale: 1 }}
              exit={{ opacity: 0, scale: 0.85 }}
              transition={{ duration: 0.12, ease: "easeOut" }}
              className="grid place-items-center"
            >
              <RefreshCw size={13} aria-hidden="true" />
            </m.span>
          )}
        </AnimatePresence>
      }
    >
      {showSyncAll && (
        <>
          <button
            type="button"
            className="vault-menu-row"
            disabled={idleActiveIds.length === 0}
            onClick={() => {
              feedback(sound, "open");
              setPopoverOpen(false);
              onSyncTrigger(idleActiveIds);
            }}
          >
            <span className="vault-menu-row-main">
              <RefreshCw size={13} className="vault-menu-icon" aria-hidden="true" />
              <span>{idleActiveIds.length === 0 ? "Syncing all…" : "Sync all"}</span>
            </span>
          </button>
          <hr className="vault-menu-sep" />
        </>
      )}

      {accounts.map((acc) => {
        const stale = acc.status === REAUTH_REQUIRED_STATUS;
        const running = runningSet.has(acc.id);
        return (
          <div key={acc.id} className="vault-account-row">
            <button
              type="button"
              className="vault-menu-row flex-1"
              disabled={running}
              title={
                stale
                  ? `Reconnect ${acc.providerLabel} (#${acc.accountName})`
                  : running
                    ? `Syncing #${acc.accountName}`
                    : `Sync #${acc.accountName}`
              }
              onClick={() => {
                feedback(sound, "open");
                setPopoverOpen(false);
                if (stale) {
                  onReconnectAccount(acc.id);
                } else {
                  onSyncTrigger([acc.id]);
                }
              }}
            >
              <span className="vault-menu-row-main min-w-0">
                <ProviderLogo logoUrl={acc.logoUrl} label={acc.providerLabel} size={14} />
                <span className="truncate font-mono text-[12.5px]">#{acc.accountName}</span>
                {stale ? (
                  <span className="text-[11px] text-red-300/90">Expired</span>
                ) : running ? (
                  <span className="text-[11px] text-white/50">Syncing…</span>
                ) : (
                  <span className="text-[11px] text-white/45">
                    {formatLastSynced(acc.lastSyncedAt)}
                  </span>
                )}
              </span>
              {stale ? (
                <ArrowUpRight size={13} className="shrink-0 text-red-300/80" aria-hidden="true" />
              ) : running ? (
                <LoaderCircle
                  size={12}
                  className="shrink-0 text-white/60 motion-safe:animate-spin [animation-duration:1.8s]"
                  aria-label="Syncing"
                />
              ) : (
                <RefreshCw size={12} className="shrink-0 text-white/35" aria-hidden="true" />
              )}
            </button>
            {running && (
              <button
                type="button"
                className="vault-account-unlink"
                aria-label={`Cancel sync for ${acc.accountName}`}
                title={`Stop syncing #${acc.accountName}`}
                onClick={() => {
                  feedback(sound, "close");
                  onSyncStop(acc.id);
                }}
              >
                <Square size={10} fill="currentColor" aria-hidden="true" />
              </button>
            )}
          </div>
        );
      })}
    </PopoverSheet>
  );
}
