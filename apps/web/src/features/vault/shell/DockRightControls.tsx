"use client";

import Link from "next/link";
import { useRef, useState, useSyncExternalStore } from "react";
import { Select } from "@base-ui/react/select";
import { m } from "motion/react";
import {
  ArrowUpRight,
  Check,
  ChevronDown,
  Ellipsis,
  Link2,
  LogOut,
  Play,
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
import { feedback, warmFeedback } from "../lib/feedback";
import { isPlayerId, PLAYER_OPTION_GROUPS, PLAYER_OPTIONS } from "../lib/preferences";
import { PopoverSheet } from "../ui/PopoverSheet";
import { useVaultShell } from "./VaultShellContext";

const REAUTH_REQUIRED_STATUS = "REAUTHORIZATION_REQUIRED";
const GLIDE_SPRING = { type: "spring" as const, stiffness: 520, damping: 36, mass: 0.7 };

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

/** Right-side dock controls: Player dropdown + Sounds + Accounts link + Sign out + Build SHAs. */
export function DockRightControls() {
  const { userName, player, onPlayerChange, sound, onSoundToggle, allAccounts, onSignOut } =
    useVaultShell();
  const [popoverOpen, setPopoverOpen] = useState(false);
  const playerListRef = useRef<HTMLDivElement>(null);
  const [playerGlide, setPlayerGlide] = useState({ y: 0, height: 30, visible: false });

  function movePlayerGlide(itemEl: HTMLElement) {
    const listEl = playerListRef.current;
    if (!listEl) return;
    const listRect = listEl.getBoundingClientRect();
    const itemRect = itemEl.getBoundingClientRect();
    setPlayerGlide({
      y: itemRect.top - listRect.top + listEl.scrollTop,
      height: itemRect.height,
      visible: true,
    });
  }
  const frontendBuildSha = getFrontendBuildSha();
  const backendBuildSha = useSyncExternalStore(
    subscribeBackendBuildSha,
    getBackendBuildSha,
    () => null,
  );
  const currentPlayerLabel = PLAYER_OPTIONS.find((p) => p.id === player)?.label ?? "VLC";
  const needsAttention = allAccounts.some((a) => a.status === REAUTH_REQUIRED_STATUS);

  return (
    <PopoverSheet
      open={popoverOpen}
      onOpenChange={(next) => {
        feedback(sound, next ? "open" : "close");
        setPopoverOpen(next);
      }}
      triggerClassName="dock-icon-btn relative"
      triggerAriaLabel={
        needsAttention ? "Library options — account needs attention" : "Library options"
      }
      triggerTitle={needsAttention ? "Account needs reconnection" : "Library options"}
      trigger={
        <>
          <Ellipsis size={16} aria-hidden="true" />
          {needsAttention && (
            <span className="vault-attention-dot vault-dock-dot" aria-hidden="true" />
          )}
        </>
      }
    >
      <div className="vault-menu-row vault-menu-row-static">
        <span className="vault-menu-row-main">
          <Play size={12} className="vault-menu-icon" aria-hidden="true" />
          <span>Player</span>
        </span>
        <Select.Root
          value={player}
          onOpenChange={(open) => {
            if (!open) setPlayerGlide((prev) => ({ ...prev, visible: false }));
          }}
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
                <Select.List
                  ref={playerListRef}
                  className="vault-glide-list relative flex flex-col gap-0.5"
                  onPointerLeave={() => setPlayerGlide((prev) => ({ ...prev, visible: false }))}
                >
                  <m.div
                    aria-hidden="true"
                    initial={false}
                    animate={{
                      y: playerGlide.y,
                      height: playerGlide.height,
                      opacity: playerGlide.visible ? 1 : 0,
                    }}
                    transition={GLIDE_SPRING}
                    className="pointer-events-none absolute inset-x-0 top-0 rounded-[7px] bg-white/[0.1]"
                  />
                  {PLAYER_OPTION_GROUPS.map((group, idx) => (
                    <Select.Group key={group.label}>
                      {idx > 0 && <hr className="vault-menu-sep" />}
                      <Select.GroupLabel className="vault-menu-label">
                        {group.label}
                      </Select.GroupLabel>
                      {group.options.map((opt) => (
                        <Select.Item
                          key={opt.id}
                          value={opt.id}
                          onPointerEnter={(e) => movePlayerGlide(e.currentTarget)}
                          onFocus={(e) => movePlayerGlide(e.currentTarget)}
                          className="vault-select-item"
                        >
                          <Select.ItemText>{opt.label}</Select.ItemText>
                          <Select.ItemIndicator>
                            <Check size={13} aria-hidden="true" />
                          </Select.ItemIndicator>
                        </Select.Item>
                      ))}
                    </Select.Group>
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

      <Link
        href="/accounts"
        transitionTypes={["page-fade"]}
        className="vault-menu-row no-underline"
        onClick={() => {
          feedback(sound, "open");
          setPopoverOpen(false);
        }}
      >
        <span className="vault-menu-row-main">
          <Link2 size={13} className="vault-menu-icon" aria-hidden="true" />
          <span>Accounts</span>
        </span>
        <span className="vault-accounts-meta">
          {needsAttention && <span className="vault-attention-dot" aria-hidden="true" />}
          <span className="vault-count-pill">{allAccounts.length}</span>
          <ArrowUpRight size={13} className="vault-chevron" aria-hidden="true" />
        </span>
      </Link>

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
        className="flex items-center justify-between gap-2 px-2 py-1 text-[10.5px] text-white/55"
        aria-label="Build versions"
      >
        <BuildShaBadge label="UI" sha={frontendBuildSha} />
        <span aria-hidden="true">·</span>
        <BuildShaBadge label="API" sha={backendBuildSha} />
      </div>
    </PopoverSheet>
  );
}
