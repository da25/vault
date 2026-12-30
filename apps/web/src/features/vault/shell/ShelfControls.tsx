"use client";

import { useEffect, useId, useState } from "react";
import Link from "next/link";
import { usePathname, useRouter } from "next/navigation";
import { Select } from "@base-ui/react/select";
import { m } from "motion/react";
import { ArrowLeft, Bookmark, Check, Film, Search, X, type LucideIcon } from "lucide-react";
import { feedback } from "../lib/feedback";
import { WarmTooltip } from "../ui/WarmTooltip";
import { useVaultShell } from "./VaultShellContext";

/**
 * Shared 3-zone sticky top dock (Option B: Centered Navigation, Circular Pills, 1680px canvas):
 * - Left: contextual controls (`← Back` on detail/accounts, sort/filters on shelves)
 * - Center: pinned dead-center navigation (`VaultTabs` by default, or scroll-revealed movie title)
 * - Right: search, sync, and global options
 */
export function VaultDock({
  left,
  center,
  right,
}: {
  left?: React.ReactNode;
  center?: React.ReactNode;
  right?: React.ReactNode;
}) {
  return (
    <header className="vault-dock">
      <div className="vault-dock-inner">
        <div className="flex min-w-0 items-center justify-self-start gap-2">{left}</div>
        <div className="flex min-w-0 items-center justify-self-center">
          {center === undefined ? <VaultTabs /> : center}
        </div>
        <div className="flex min-w-0 items-center justify-self-end gap-2">{right}</div>
      </div>
    </header>
  );
}

/** Smart Back button: steps back in-app history when available, otherwise returns to `/library`. */
export function DockBackButton({ fallbackHref = "/library" }: { fallbackHref?: string }) {
  const router = useRouter();
  const { sound } = useVaultShell();

  return (
    <WarmTooltip label="Back">
      <button
        type="button"
        className="dock-icon-btn"
        aria-label="Back"
        onClick={() => {
          feedback(sound, "close");
          const isExternalReferrer =
            Boolean(document.referrer) && !document.referrer.startsWith(window.location.origin);
          if (window.history.length > 1 && !isExternalReferrer) {
            router.back();
          } else {
            router.push(fallbackHref);
          }
        }}
      >
        <ArrowLeft size={14} aria-hidden="true" />
      </button>
    </WarmTooltip>
  );
}

/** SF Symbols-style filled filmstrip with transparent sprocket and frame-divider cutouts. */
export function FilmFilledIcon({ size = 13, className }: { size?: number; className?: string }) {
  return (
    <svg
      width={size}
      height={size}
      viewBox="0 0 24 24"
      fill="currentColor"
      className={className}
      aria-hidden="true"
    >
      <path
        fillRule="evenodd"
        clipRule="evenodd"
        d="M4 2h16a2 2 0 0 1 2 2v16a2 2 0 0 1-2 2H4a2 2 0 0 1-2-2V4a2 2 0 0 1 2-2Zm.2 3.2v2.4h2.2V5.2H4.2Zm0 5.6v2.4h2.2v-2.4H4.2Zm0 5.6v2.4h2.2v-2.4H4.2Zm13.4-11.2v2.4h2.2V5.2h-2.2Zm0 5.6v2.4h2.2v-2.4h-2.2Zm0 5.6v2.4h2.2v-2.4h-2.2ZM8.2 11v2h7.6v-2H8.2Z"
      />
    </svg>
  );
}

let lastVaultTabState: { x: number; hasActive: boolean } | null = null;

/** Route-based segmented navigation between `/library` and `/watchlist` with spring-gliding thumb and active-tab scroll-to-top. */
export function VaultTabs() {
  const pathname = usePathname();
  const { sound } = useVaultShell();
  const isLibrary = pathname === "/library";
  const isWatchlist = pathname === "/watchlist";
  const hasActive = isLibrary || isWatchlist;
  const [mountFrom] = useState(() => lastVaultTabState);
  const targetX = hasActive ? (isWatchlist ? 36 : 0) : (mountFrom?.x ?? 0);

  useEffect(() => {
    lastVaultTabState = { x: targetX, hasActive };
  }, [targetX, hasActive]);

  const initialThumb = mountFrom
    ? {
        x: mountFrom.hasActive ? mountFrom.x : targetX,
        opacity: mountFrom.hasActive ? 1 : 0,
        scale: mountFrom.hasActive ? 1 : 0.88,
      }
    : false;

  return (
    <nav className="vault-tab-group" aria-label="Vault view">
      <m.span
        aria-hidden="true"
        initial={initialThumb}
        animate={{
          x: targetX,
          opacity: hasActive ? 1 : 0,
          scale: hasActive ? 1 : 0.88,
        }}
        transition={{ type: "spring", stiffness: 420, damping: 32, mass: 0.8 }}
        className="pointer-events-none absolute left-[2px] top-[2px] h-6 w-[34px] rounded-full bg-white/[0.14]"
      />
      <WarmTooltip label="Library">
        <Link
          href="/library"
          transitionTypes={["tab-left"]}
          className="vault-tab-btn no-underline"
          aria-label="Library"
          aria-current={isLibrary ? "page" : undefined}
          data-active={isLibrary || undefined}
          onClick={(e) => {
            if (isLibrary) {
              e.preventDefault();
              window.scrollTo({ top: 0, behavior: "smooth" });
            } else {
              feedback(sound, "open");
            }
          }}
        >
          {isLibrary ? <FilmFilledIcon size={13} /> : <Film size={13} aria-hidden="true" />}
        </Link>
      </WarmTooltip>
      <WarmTooltip label="Watchlist">
        <Link
          href="/watchlist"
          transitionTypes={["tab-right"]}
          className="vault-tab-btn no-underline"
          aria-label="Watchlist"
          aria-current={isWatchlist ? "page" : undefined}
          data-active={isWatchlist || undefined}
          onClick={(e) => {
            if (isWatchlist) {
              e.preventDefault();
              window.scrollTo({ top: 0, behavior: "smooth" });
            } else {
              feedback(sound, "open");
            }
          }}
        >
          <Bookmark size={13} fill={isWatchlist ? "currentColor" : "none"} aria-hidden="true" />
        </Link>
      </WarmTooltip>
    </nav>
  );
}

export interface SortOption<T extends string> {
  value: T;
  label: string;
  icon: LucideIcon;
  iconClassName?: string;
  triggerClassName?: string;
}

export function SortSelect<T extends string>({
  value,
  options,
  sound,
  onChange,
  labelPrefix = "Sort",
}: {
  value: T;
  options: readonly SortOption<T>[];
  sound: boolean;
  onChange: (next: T) => void;
  labelPrefix?: string;
}) {
  const [hoveredIdx, setHoveredIdx] = useState<number>(-1);
  const current = options.find((o) => o.value === value) ?? options[0];
  const ActiveIcon = current?.icon;
  const triggerLabel = current ? `${labelPrefix}: ${current.label}` : labelPrefix;

  return (
    <Select.Root
      value={value}
      onOpenChange={(open) => {
        if (!open) setHoveredIdx(-1);
      }}
      onValueChange={(next) => {
        if (!next) return;
        feedback(sound, "open");
        onChange(next as T);
      }}
    >
      <WarmTooltip label={triggerLabel}>
        <Select.Trigger
          className={`dock-icon-btn ${current?.triggerClassName ?? ""}`}
          aria-label={triggerLabel}
        >
          {ActiveIcon && <ActiveIcon size={14} aria-hidden="true" />}
        </Select.Trigger>
      </WarmTooltip>
      <Select.Portal>
        <Select.Positioner
          alignItemWithTrigger={false}
          side="bottom"
          align="start"
          sideOffset={6}
          className="vault-select-layer"
        >
          <Select.Popup className="vault-select-popup">
            <Select.List
              className="vault-glide-list relative flex flex-col gap-[2px]"
              onPointerLeave={() => setHoveredIdx(-1)}
            >
              <m.div
                aria-hidden="true"
                initial={false}
                animate={{
                  y: hoveredIdx >= 0 ? hoveredIdx * 32 : 0,
                  opacity: hoveredIdx >= 0 ? 1 : 0,
                }}
                transition={{ type: "spring", stiffness: 520, damping: 36, mass: 0.7 }}
                className="pointer-events-none absolute inset-x-0 top-0 h-[30px] rounded-[7px] bg-white/[0.1]"
              />
              {options.map((opt, idx) => {
                const Icon = opt.icon;
                return (
                  <Select.Item
                    key={opt.value}
                    value={opt.value}
                    onPointerEnter={() => setHoveredIdx(idx)}
                    onFocus={() => setHoveredIdx(idx)}
                    className="vault-select-item"
                  >
                    <span className="flex items-center gap-2">
                      <Icon
                        size={13}
                        className={opt.iconClassName ?? "text-white/55"}
                        aria-hidden="true"
                      />
                      <Select.ItemText>{opt.label}</Select.ItemText>
                    </span>
                    <Select.ItemIndicator>
                      <Check size={13} />
                    </Select.ItemIndicator>
                  </Select.Item>
                );
              })}
            </Select.List>
          </Select.Popup>
        </Select.Positioner>
      </Select.Portal>
    </Select.Root>
  );
}

const EDITABLE_FIELD_SELECTOR = "input, textarea, select, [contenteditable]";

export function SearchPill({
  value,
  expanded,
  inputRef,
  sound,
  placeholder = "Search…",
  onExpandedChange,
  onChange,
  onSubmit,
}: {
  value: string;
  expanded: boolean;
  inputRef: React.RefObject<HTMLInputElement | null>;
  sound: boolean;
  placeholder?: string;
  onExpandedChange: (next: boolean) => void;
  onChange: (next: string) => void;
  onSubmit?: (query: string) => void;
}) {
  const inputId = useId();

  useEffect(() => {
    function onKeyDown(event: KeyboardEvent) {
      if (event.key !== "/" || event.metaKey || event.ctrlKey || event.altKey) return;
      const target = event.target;
      if (target instanceof HTMLElement && target.closest(EDITABLE_FIELD_SELECTOR)) return;
      event.preventDefault();
      feedback(sound, "open");
      onExpandedChange(true);
      requestAnimationFrame(() => inputRef.current?.focus());
    }
    window.addEventListener("keydown", onKeyDown);
    return () => window.removeEventListener("keydown", onKeyDown);
  }, [inputRef, onExpandedChange, sound]);

  return (
    <div
      className="vault-search-pill"
      data-expanded={expanded || undefined}
      onBlur={(e) => {
        if (!e.currentTarget.contains(e.relatedTarget) && value.length === 0) {
          onExpandedChange(false);
        }
      }}
    >
      <button
        type="button"
        className="vault-search-toggle"
        aria-label="Search media"
        title="Search (/)"
        aria-expanded={expanded}
        onClick={() => {
          if (!expanded) feedback(sound, "open");
          onExpandedChange(true);
          requestAnimationFrame(() => inputRef.current?.focus());
        }}
      >
        <Search size={14} aria-hidden="true" />
      </button>
      <input
        ref={inputRef}
        id={inputId}
        name="q"
        type="search"
        autoComplete="off"
        spellCheck={false}
        value={value}
        tabIndex={expanded ? 0 : -1}
        onFocus={() => onExpandedChange(true)}
        onKeyDown={(e) => {
          if (e.key === "Escape") {
            e.preventDefault();
            feedback(sound, "close");
            onChange("");
            onExpandedChange(false);
            inputRef.current?.blur();
          } else if (
            e.key === "Enter" &&
            !e.nativeEvent.isComposing &&
            e.keyCode !== 229 &&
            onSubmit
          ) {
            const trimmed = value.trim();
            if (trimmed) {
              e.preventDefault();
              feedback(sound, "open");
              onSubmit(trimmed);
            }
          }
        }}
        onChange={(e) => onChange(e.target.value)}
        placeholder={placeholder}
        aria-label="Search media"
        className="vault-search-input"
      />
      <button
        type="button"
        className="vault-search-clear"
        data-visible={value.length > 0 || undefined}
        aria-hidden={value.length === 0}
        tabIndex={value.length > 0 ? 0 : -1}
        aria-label="Clear search"
        onMouseDown={(e) => e.preventDefault()}
        onClick={() => {
          feedback(sound, "close");
          onChange("");
          inputRef.current?.focus();
        }}
      >
        <X size={12} aria-hidden="true" />
      </button>
    </div>
  );
}
