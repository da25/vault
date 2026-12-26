"use client";

import { useId } from "react";
import Link from "next/link";
import { usePathname } from "next/navigation";
import { Select } from "@base-ui/react/select";
import { Bookmark, Check, Film, Search, X, type LucideIcon } from "lucide-react";
import { feedback } from "../lib/feedback";
import { useVaultShell } from "./VaultShellContext";

export function VaultDock({ left, right }: { left: React.ReactNode; right: React.ReactNode }) {
  return (
    <header className="vault-dock">
      <div className="vault-dock-inner">
        <div className="flex items-center gap-2">{left}</div>
        <div className="flex items-center gap-2">{right}</div>
      </div>
    </header>
  );
}

/** Route-based segmented navigation between `/library` and `/watchlist`. */
export function VaultTabs() {
  const pathname = usePathname();
  const { sound } = useVaultShell();
  const isLibrary = pathname === "/library";
  const isWatchlist = pathname === "/watchlist";

  return (
    <nav className="vault-tab-group" aria-label="Vault view">
      <Link
        href="/library"
        className="vault-tab-btn no-underline"
        aria-label="Library"
        title="Library"
        aria-current={isLibrary ? "page" : undefined}
        data-active={isLibrary || undefined}
        onClick={() => {
          if (!isLibrary) feedback(sound, "open");
        }}
      >
        <Film size={13} aria-hidden="true" />
      </Link>
      <Link
        href="/watchlist"
        className="vault-tab-btn no-underline"
        aria-label="Watchlist"
        title="Watchlist"
        aria-current={isWatchlist ? "page" : undefined}
        data-active={isWatchlist || undefined}
        onClick={() => {
          if (!isWatchlist) feedback(sound, "open");
        }}
      >
        <Bookmark size={13} aria-hidden="true" />
      </Link>
    </nav>
  );
}

export interface SortOption<T extends string> {
  value: T;
  label: string;
  icon: LucideIcon;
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
  const current = options.find((o) => o.value === value) ?? options[0];
  const ActiveIcon = current?.icon;
  const triggerLabel = current ? `${labelPrefix}: ${current.label}` : labelPrefix;

  return (
    <Select.Root
      value={value}
      onValueChange={(next) => {
        if (!next) return;
        feedback(sound, "open");
        onChange(next as T);
      }}
    >
      <Select.Trigger className="dock-icon-btn" aria-label={triggerLabel} title={triggerLabel}>
        {ActiveIcon && <ActiveIcon size={14} aria-hidden="true" />}
      </Select.Trigger>
      <Select.Portal>
        <Select.Positioner
          alignItemWithTrigger={false}
          side="bottom"
          align="start"
          sideOffset={6}
          className="vault-select-layer"
        >
          <Select.Popup className="vault-select-popup">
            <Select.List className="flex flex-col gap-0.5">
              {options.map((opt) => {
                const Icon = opt.icon;
                return (
                  <Select.Item key={opt.value} value={opt.value} className="vault-select-item">
                    <span className="flex items-center gap-2">
                      <Icon size={13} className="text-white/55" aria-hidden="true" />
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

export function SearchPill({
  value,
  expanded,
  inputRef,
  sound,
  onExpandedChange,
  onChange,
}: {
  value: string;
  expanded: boolean;
  inputRef: React.RefObject<HTMLInputElement | null>;
  sound: boolean;
  onExpandedChange: (next: boolean) => void;
  onChange: (next: string) => void;
}) {
  const inputId = useId();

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
          }
        }}
        onChange={(e) => onChange(e.target.value)}
        placeholder="Search"
        aria-label="Search media"
        className="vault-search-input"
      />
      {value.length > 0 && (
        <button
          type="button"
          className="vault-search-clear"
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
      )}
    </div>
  );
}
