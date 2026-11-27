"use client";

import { useState } from "react";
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
import { PLAYER_OPTIONS, type PlayerId } from "../lib/preferences";
import { feedback, warmFeedback } from "../lib/feedback";

export type MockSyncPhase = "idle" | "syncing" | "ready";

export interface ConnectedAccount {
  id: string;
  providerLabel: string;
  badge: string;
  accountName: string;
}

/** Single 3-state wordless sync button on the top bar: idle (sync) -> syncing (hover to cancel) -> ready (solid white refresh). */
export function TopBarSyncControl({
  syncPhase,
  sound,
  onSyncTrigger,
  onSyncStop,
  onPullNew,
}: {
  syncPhase: MockSyncPhase;
  sound: boolean;
  onSyncTrigger: () => void;
  onSyncStop: () => void;
  onPullNew: () => void;
}) {
  const [hovered, setHovered] = useState(false);
  const isReady = syncPhase === "ready";
  const isSyncing = syncPhase === "syncing";

  return (
    <motion.button
      type="button"
      whileTap={{ scale: 0.94 }}
      className="dock-icon-btn next-sync-btn"
      data-phase={syncPhase}
      aria-label={
        isReady
          ? "Refresh library with new updates"
          : isSyncing
            ? "Stop sync"
            : "Sync library"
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
          onSyncTrigger();
        }
      }}
    >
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
              <LoaderCircle size={14} className="motion-safe:animate-spin [animation-duration:1.8s]" aria-hidden="true" />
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
    </motion.button>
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
  onRequestDisconnect: (account: ConnectedAccount) => void;
  onAddAccount: () => void;
  onSignOut: () => void;
}) {
  const [popoverOpen, setPopoverOpen] = useState(false);
  const [accountsExpanded, setAccountsExpanded] = useState(false);
  const currentPlayer = PLAYER_OPTIONS.find((p) => p.id === player) ?? PLAYER_OPTIONS[0];

  return (
    <Popover.Root
      open={popoverOpen}
      onOpenChange={(next) => {
        feedback(sound, next ? "open" : "close");
        setPopoverOpen(next);
        if (!next) setAccountsExpanded(false);
      }}
    >
      <Popover.Trigger className="dock-icon-btn" aria-label="Library options" title="Library options">
        <Ellipsis size={16} aria-hidden="true" />
      </Popover.Trigger>
      <Popover.Portal>
        <Popover.Positioner align="end" sideOffset={6} className="next-menu-positioner">
          <Popover.Popup className="next-sheet-popup">
            <div className="next-menu-row next-menu-row-static">
              <span className="next-menu-row-main">
                <Play size={12} className="next-menu-icon" aria-hidden="true" />
                <span>Player</span>
              </span>
              <Select.Root
                value={player}
                onValueChange={(value) => {
                  if (value === "iina" || value === "infuse" || value === "vlc") {
                    onPlayerChange(value);
                    feedback(sound, "open");
                  }
                }}
              >
                <Select.Trigger className="next-inline-select" aria-label="Select player">
                  <Select.Value>{currentPlayer.label}</Select.Value>
                  <Select.Icon className="vault-select-icon">
                    <ChevronDown size={12} />
                  </Select.Icon>
                </Select.Trigger>
                <Select.Portal>
                  <Select.Positioner alignItemWithTrigger={false} side="bottom" align="end" sideOffset={4} className="next-select-layer">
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
              className="next-menu-row"
              aria-pressed={sound}
              onClick={() => {
                if (!sound) warmFeedback();
                feedback(!sound, "open");
                onSoundToggle();
              }}
            >
              <span className="next-menu-row-main">
                {sound ? (
                  <Volume2 size={13} className="next-menu-icon" aria-hidden="true" />
                ) : (
                  <VolumeX size={13} className="next-menu-icon" aria-hidden="true" />
                )}
                <span>Sounds</span>
              </span>
              <span className="next-toggle-pill" data-on={sound || undefined} aria-hidden="true" />
            </button>

            <div className="next-menu-sep" role="separator" />

            <button
              type="button"
              className="next-menu-row"
              aria-expanded={accountsExpanded}
              onClick={() => {
                feedback(sound, accountsExpanded ? "close" : "open");
                setAccountsExpanded((v) => !v);
              }}
            >
              <span className="next-menu-row-main">
                <Link2 size={13} className="next-menu-icon" aria-hidden="true" />
                <span>Accounts</span>
              </span>
              <span className="next-accounts-meta">
                <span className="next-count-pill">{accounts.length}</span>
                <ChevronDown
                  size={13}
                  className="next-chevron"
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
                  <div className="next-accounts-list">
                    {accounts.map((acc) => (
                      <div key={acc.id} className="next-account-row">
                        <span className="next-account-info">
                          <span className="next-provider-badge">{acc.badge}</span>
                          <span className="next-account-name" title={`${acc.providerLabel} · ${acc.accountName}`}>
                            {acc.accountName}
                          </span>
                        </span>
                        <button
                          type="button"
                          className="next-account-unlink"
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
                      </div>
                    ))}

                    <button
                      type="button"
                      className="next-menu-row next-add-account"
                      onClick={() => {
                        feedback(sound, "open");
                        setPopoverOpen(false);
                        onAddAccount();
                      }}
                    >
                      <span className="next-menu-row-main">
                        <Plus size={13} className="next-menu-icon" aria-hidden="true" />
                        <span>Add account</span>
                      </span>
                    </button>
                  </div>
                </motion.div>
              )}
            </AnimatePresence>

            <div className="next-menu-sep" role="separator" />

            {userName && <span className="next-menu-label">{userName}</span>}
            <button
              type="button"
              className="next-menu-row"
              onClick={() => {
                feedback(sound, "close");
                setPopoverOpen(false);
                onSignOut();
              }}
            >
              <span className="next-menu-row-main">
                <LogOut size={13} className="next-menu-icon" aria-hidden="true" />
                <span>Sign out</span>
              </span>
            </button>
          </Popover.Popup>
        </Popover.Positioner>
      </Popover.Portal>
    </Popover.Root>
  );
}

export type PreviewView = "shelf" | "loading" | "empty" | "no-match" | "signin" | "connect";

/** Temporary bottom-left preview bar for inspecting all /next states without extra routes. */
export function PreviewStateBar({
  view,
  onViewChange,
  syncPhase,
  onCycleSync,
  toastVisible,
  onToggleToast,
}: {
  view: PreviewView;
  onViewChange: (v: PreviewView) => void;
  syncPhase: MockSyncPhase;
  onCycleSync: () => void;
  toastVisible: boolean;
  onToggleToast: () => void;
}) {
  const views: { id: PreviewView; label: string }[] = [
    { id: "shelf", label: "Shelf" },
    { id: "loading", label: "Loading" },
    { id: "empty", label: "Empty" },
    { id: "no-match", label: "No match" },
    { id: "signin", label: "Sign in" },
    { id: "connect", label: "Connect" },
  ];

  return (
    <div className="next-variant-bar" role="region" aria-label="Preview states">
      {views.map((item) => (
        <button
          key={item.id}
          type="button"
          className="next-variant-btn"
          data-active={view === item.id || undefined}
          onClick={() => onViewChange(item.id)}
        >
          {item.label}
        </button>
      ))}
      <span className="next-variant-divider" aria-hidden="true" />
      <button type="button" className="next-variant-btn" onClick={onCycleSync}>
        Sync: {syncPhase}
      </button>
      <button
        type="button"
        className="next-variant-btn"
        data-active={toastVisible || undefined}
        onClick={onToggleToast}
      >
        Toast
      </button>
    </div>
  );
}
