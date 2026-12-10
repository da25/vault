"use client";

import { useState, useSyncExternalStore } from "react";
import { Popover } from "@base-ui/react/popover";
import { Select } from "@base-ui/react/select";
import { AnimatePresence, motion } from "motion/react";
import {
  ArrowDownToLine,
  Check,
  ChevronDown,
  Ellipsis,
  Link2,
  LoaderCircle,
  LogOut,
  Play,
  Plus,
  RefreshCw,
  Square,
  Unlink,
  Volume2,
  VolumeX,
} from "lucide-react";
import {
  buildCommitUrl,
  formatShortBuildSha,
  getBackendBuildSha,
  getFrontendBuildSha,
  subscribeBackendBuildSha,
} from "@/lib/http";
import { isPlayerId, PLAYER_OPTIONS, type PlayerId } from "../lib/preferences";
import { feedback, warmFeedback } from "../lib/feedback";
import type { Provider } from "../lib/queries";
import { ProviderLogo } from "./BrandLogos";

export type SyncPhase = "idle" | "syncing" | "ready";

export interface ConnectedAccount {
  id: string;
  provider: Provider["id"];
  providerLabel: string;
  logoUrl?: string;
  accountName: string;
  status: "ACTIVE" | "REAUTHORIZATION_REQUIRED";
  lastSyncedAt?: string | null;
}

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

/** Multi-select connection filter popover positioned next to the sort dropdown. */
export function ConnectionFilterControl({
  accounts,
  selectedIds,
  sound,
  onChange,
}: {
  accounts: ConnectedAccount[];
  selectedIds: string[];
  sound: boolean;
  onChange: (nextIds: string[]) => void;
}) {
  const [open, setOpen] = useState(false);
  const allSelected = selectedIds.length === 0;

  const toggle = (id: string) => {
    feedback(sound, "open");
    if (allSelected) {
      onChange([id]);
      return;
    }
    const next = selectedIds.includes(id)
      ? selectedIds.filter((x) => x !== id)
      : [...selectedIds, id];
    onChange(next.length === 0 || next.length === accounts.length ? [] : next);
  };

  return (
    <Popover.Root
      open={open}
      onOpenChange={(next) => {
        feedback(sound, next ? "open" : "close");
        setOpen(next);
      }}
    >
      <Popover.Trigger
        className="vault-select-trigger"
        aria-label="Filter library by connection"
        title="Filter by connection"
      >
        <span>{allSelected ? "All" : `${selectedIds.length}/${accounts.length}`}</span>
        <ChevronDown size={13} className="vault-select-icon" aria-hidden="true" />
      </Popover.Trigger>
      <Popover.Portal>
        <Popover.Positioner align="start" sideOffset={6} className="vault-menu-positioner">
          <Popover.Popup className="vault-sheet-popup">
            <button
              type="button"
              className="vault-menu-row"
              aria-pressed={allSelected}
              onClick={() => {
                feedback(sound, "open");
                onChange([]);
              }}
            >
              <span className="vault-menu-row-main">
                <span>All connections</span>
              </span>
              {allSelected && <Check size={13} aria-hidden="true" />}
            </button>
            <hr className="vault-menu-sep" />
            {accounts.map((acc) => {
              const checked = !allSelected && selectedIds.includes(acc.id);
              return (
                <button
                  key={acc.id}
                  type="button"
                  className="vault-menu-row"
                  aria-pressed={checked}
                  onClick={() => toggle(acc.id)}
                >
                  <span className="vault-menu-row-main min-w-0">
                    <ProviderLogo logoUrl={acc.logoUrl} label={acc.providerLabel} size={14} />
                    <span className="truncate">{acc.accountName}</span>
                  </span>
                  {checked && <Check size={13} className="shrink-0" aria-hidden="true" />}
                </button>
              );
            })}
          </Popover.Popup>
        </Popover.Positioner>
      </Popover.Portal>
    </Popover.Root>
  );
}

/** 3-state wordless sync button: 1-click when single account or ready; multi-select popover when multiple accounts are linked. */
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
  const [hovered, setHovered] = useState(false);
  const [popoverOpen, setPopoverOpen] = useState(false);
  const activeAccounts = accounts.filter((a) => a.status === "ACTIVE");
  const [pickedIds, setPickedIds] = useState<string[]>(() => activeAccounts.map((a) => a.id));
  const isReady = syncPhase === "ready";
  const isSyncing = syncPhase === "syncing";
  const useMultiSelect = !isReady && accounts.length > 0;

  const effectivePicked = pickedIds.filter((id) => activeAccounts.some((a) => a.id === id));
  const syncButtonLabel =
    effectivePicked.length === 0
      ? "Sync"
      : effectivePicked.length === activeAccounts.length
        ? "Sync all"
        : `Sync ${effectivePicked.length}/${activeAccounts.length}`;

  const buttonContent = (
    <AnimatePresence mode="wait" initial={false}>
      {isReady ? (
        <motion.span
          key="ready"
          initial={{ opacity: 0, y: -3 }}
          animate={{ opacity: 1, y: 0 }}
          exit={{ opacity: 0, y: 3 }}
          transition={{ duration: 0.16, ease: "easeOut" }}
          className="grid place-items-center"
        >
          <ArrowDownToLine size={14} aria-hidden="true" />
        </motion.span>
      ) : isSyncing ? (
        <motion.span
          key={hovered ? "stop" : "spin"}
          initial={{ opacity: 0, scale: 0.85 }}
          animate={{ opacity: 1, scale: 1 }}
          exit={{ opacity: 0, scale: 0.85 }}
          transition={{ duration: 0.12, ease: "easeOut" }}
          className="grid place-items-center"
        >
          {hovered ? (
            <Square size={10} fill="currentColor" aria-hidden="true" />
          ) : (
            <LoaderCircle
              size={14}
              className="motion-safe:animate-spin [animation-duration:1.8s]"
              aria-hidden="true"
            />
          )}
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
  );

  if (useMultiSelect) {
    return (
      <Popover.Root
        open={popoverOpen}
        onOpenChange={(next) => {
          feedback(sound, next ? "open" : "close");
          if (next) {
            setPickedIds(activeAccounts.map((a) => a.id));
          }
          setPopoverOpen(next);
        }}
      >
        <Popover.Trigger
          className="dock-icon-btn vault-sync-btn"
          data-phase={syncPhase}
          aria-label="Choose connections to sync"
          title="Sync connections"
        >
          {buttonContent}
        </Popover.Trigger>
        <Popover.Portal>
          <Popover.Positioner align="end" sideOffset={6} className="vault-menu-positioner">
            <Popover.Popup className="vault-sheet-popup">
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
                          prev.includes(acc.id)
                            ? prev.filter((id) => id !== acc.id)
                            : [...prev, acc.id],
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
            </Popover.Popup>
          </Popover.Positioner>
        </Popover.Portal>
      </Popover.Root>
    );
  }

  return (
    <motion.button
      type="button"
      whileTap={{ scale: 0.94 }}
      className="dock-icon-btn vault-sync-btn"
      data-phase={syncPhase}
      aria-label={
        isReady ? "Refresh library with new updates" : isSyncing ? "Stop sync" : "Sync library"
      }
      title={
        isReady
          ? "Updates ready — click to refresh"
          : isSyncing
            ? "Syncing — click to cancel"
            : "Sync library"
      }
      onPointerEnter={() => setHovered(true)}
      onPointerLeave={() => setHovered(false)}
      onClick={() => {
        if (isReady) {
          feedback(sound, "open");
          onPullNew();
        } else if (isSyncing) {
          feedback(sound, "close");
          onSyncStop();
        } else {
          feedback(sound, "open");
          const ids =
            activeAccounts.length > 0 ? activeAccounts.map((a) => a.id) : accounts.map((a) => a.id);
          onSyncTrigger(ids);
        }
      }}
    >
      {buttonContent}
    </motion.button>
  );
}

function BuildShaBadge({ label, sha }: { label: string; sha: string | null }) {
  if (!sha) {
    return (
      <span>
        {label} <span className="font-mono">—</span>
      </span>
    );
  }
  const shortSha = formatShortBuildSha(sha);
  const href = buildCommitUrl(sha);
  return (
    <span>
      {label}{" "}
      {href ? (
        <a
          href={href}
          target="_blank"
          rel="noopener noreferrer"
          className="font-mono underline-offset-2 transition-colors hover:text-white/80 hover:underline"
          title={`${label} commit ${sha}`}
        >
          {shortSha}
        </a>
      ) : (
        <span className="font-mono" title={`${label} build ${sha}`}>
          {shortSha}
        </span>
      )}
    </span>
  );
}

/** Right-side dock controls: Compact Sheet popover (Player dropdown + Sounds + expandable Accounts + Sign out). */
export function DockRightControls({
  userName,
  player,
  onPlayerChange,
  sound,
  onSoundToggle,
  accounts,
  onReconnectAccount,
  onRequestDisconnect,
  onAddAccount,
  onSignOut,
}: {
  userName?: string | null;
  player: PlayerId;
  onPlayerChange: (id: PlayerId) => void;
  sound: boolean;
  onSoundToggle: () => void;
  accounts: ConnectedAccount[];
  onReconnectAccount: (id: string) => void;
  onRequestDisconnect: (account: ConnectedAccount) => void;
  onAddAccount: () => void;
  onSignOut: () => void;
}) {
  const [popoverOpen, setPopoverOpen] = useState(false);
  const [accountsExpanded, setAccountsExpanded] = useState(false);
  const frontendBuildSha = getFrontendBuildSha();
  const backendBuildSha = useSyncExternalStore(
    subscribeBackendBuildSha,
    getBackendBuildSha,
    () => null,
  );
  const currentPlayerLabel = PLAYER_OPTIONS.find((p) => p.id === player)?.label ?? "IINA";
  const needsAttention = accounts.some((a) => a.status === REAUTH_REQUIRED_STATUS);

  return (
    <Popover.Root
      open={popoverOpen}
      onOpenChange={(next) => {
        feedback(sound, next ? "open" : "close");
        setPopoverOpen(next);
        if (!next) setAccountsExpanded(false);
      }}
    >
      <Popover.Trigger
        className="dock-icon-btn relative"
        aria-label={
          needsAttention ? "Library options — account needs attention" : "Library options"
        }
        title={needsAttention ? "Account needs reconnection" : "Library options"}
      >
        <Ellipsis size={16} aria-hidden="true" />
        {needsAttention && (
          <span className="vault-attention-dot vault-dock-dot" aria-hidden="true" />
        )}
      </Popover.Trigger>
      <Popover.Portal>
        <Popover.Positioner align="end" sideOffset={6} className="vault-menu-positioner">
          <Popover.Popup className="vault-sheet-popup">
            <div className="vault-menu-row vault-menu-row-static">
              <span className="vault-menu-row-main">
                <Play size={12} className="vault-menu-icon" aria-hidden="true" />
                <span>Player</span>
              </span>
              <Select.Root
                value={player}
                onValueChange={(value) => {
                  if (value && isPlayerId(value)) {
                    onPlayerChange(value);
                    feedback(sound, "open");
                  }
                }}
              >
                <Select.Trigger className="vault-inline-select" aria-label="Select player">
                  <Select.Value>{currentPlayerLabel}</Select.Value>
                  <Select.Icon className="vault-select-icon">
                    <ChevronDown size={12} />
                  </Select.Icon>
                </Select.Trigger>
                <Select.Portal>
                  <Select.Positioner
                    alignItemWithTrigger={false}
                    side="bottom"
                    align="end"
                    sideOffset={4}
                    className="vault-select-layer"
                  >
                    <Select.Popup className="vault-select-popup">
                      <Select.List className="flex flex-col gap-0.5">
                        {PLAYER_OPTIONS.map((opt) => (
                          <Select.Item key={opt.id} value={opt.id} className="vault-select-item">
                            <Select.ItemText>{opt.label}</Select.ItemText>
                            <Select.ItemIndicator>
                              <Check size={13} />
                            </Select.ItemIndicator>
                          </Select.Item>
                        ))}
                      </Select.List>
                    </Select.Popup>
                  </Select.Positioner>
                </Select.Portal>
              </Select.Root>
            </div>

            <button
              type="button"
              className="vault-menu-row"
              aria-pressed={sound}
              onClick={() => {
                if (!sound) warmFeedback();
                feedback(!sound, "open");
                onSoundToggle();
              }}
            >
              <span className="vault-menu-row-main">
                {sound ? (
                  <Volume2 size={13} className="vault-menu-icon" aria-hidden="true" />
                ) : (
                  <VolumeX size={13} className="vault-menu-icon" aria-hidden="true" />
                )}
                <span>Sounds</span>
              </span>
              <span className="vault-toggle-pill" data-on={sound || undefined} aria-hidden="true" />
            </button>

            <hr className="vault-menu-sep" />

            <button
              type="button"
              className="vault-menu-row"
              aria-expanded={accountsExpanded}
              onClick={() => {
                feedback(sound, accountsExpanded ? "close" : "open");
                setAccountsExpanded((v) => !v);
              }}
            >
              <span className="vault-menu-row-main">
                <Link2 size={13} className="vault-menu-icon" aria-hidden="true" />
                <span>Accounts</span>
              </span>
              <span className="vault-accounts-meta">
                {needsAttention && <span className="vault-attention-dot" aria-hidden="true" />}
                <span className="vault-count-pill">{accounts.length}</span>
                <ChevronDown
                  size={13}
                  className="vault-chevron"
                  data-open={accountsExpanded || undefined}
                  aria-hidden="true"
                />
              </span>
            </button>

            <AnimatePresence initial={false}>
              {accountsExpanded && (
                <motion.div
                  key="accounts-list"
                  initial={{ height: 0, opacity: 0 }}
                  animate={{ height: "auto", opacity: 1 }}
                  exit={{ height: 0, opacity: 0 }}
                  transition={{ duration: 0.18, ease: "easeOut" }}
                  className="overflow-hidden"
                >
                  <div className="vault-accounts-list">
                    {accounts.map((acc) => {
                      const stale = acc.status === REAUTH_REQUIRED_STATUS;
                      return (
                        <div key={acc.id} className="vault-account-row">
                          <span className="vault-account-info">
                            <ProviderLogo
                              logoUrl={acc.logoUrl}
                              label={acc.providerLabel}
                              size={15}
                            />
                            <span
                              className="vault-account-name"
                              title={`${acc.providerLabel} · ${acc.accountName}`}
                            >
                              {acc.accountName}
                            </span>
                            {stale && (
                              <span className="vault-attention-dot" title="Reconnection required" />
                            )}
                          </span>
                          <span className="vault-account-actions">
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
                            <button
                              type="button"
                              className="vault-account-unlink"
                              aria-label={`Disconnect ${acc.accountName}`}
                              title={`Disconnect ${acc.accountName}`}
                              onClick={() => {
                                feedback(sound, "close");
                                setPopoverOpen(false);
                                onRequestDisconnect(acc);
                              }}
                            >
                              <Unlink size={12} aria-hidden="true" />
                            </button>
                          </span>
                        </div>
                      );
                    })}

                    <button
                      type="button"
                      className="vault-menu-row vault-add-account"
                      onClick={() => {
                        feedback(sound, "open");
                        setPopoverOpen(false);
                        onAddAccount();
                      }}
                    >
                      <span className="vault-menu-row-main">
                        <Plus size={13} className="vault-menu-icon" aria-hidden="true" />
                        <span>Add account</span>
                      </span>
                    </button>
                  </div>
                </motion.div>
              )}
            </AnimatePresence>

            <hr className="vault-menu-sep" />

            {userName && <span className="vault-menu-label">{userName}</span>}
            <button
              type="button"
              className="vault-menu-row"
              onClick={() => {
                feedback(sound, "close");
                setPopoverOpen(false);
                onSignOut();
              }}
            >
              <span className="vault-menu-row-main">
                <LogOut size={13} className="vault-menu-icon" aria-hidden="true" />
                <span>Sign out</span>
              </span>
            </button>

            <hr className="vault-menu-sep" />

            <div
              className="flex items-center justify-between gap-2 px-2 py-1 text-[10.5px] text-white/35"
              aria-label="Build versions"
            >
              <BuildShaBadge label="UI" sha={frontendBuildSha} />
              <span aria-hidden="true">·</span>
              <BuildShaBadge label="API" sha={backendBuildSha} />
            </div>
          </Popover.Popup>
        </Popover.Positioner>
      </Popover.Portal>
    </Popover.Root>
  );
}
