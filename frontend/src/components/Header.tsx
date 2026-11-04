"use client";

import { useCallback, useEffect, useRef, useState } from "react";
import { useSearchParams } from "next/navigation";
import { RotateCcw, ChevronDown } from "lucide-react";
import type { SyncStatus } from "@/types/movies";

interface HeaderProps {
  sortBy: "added" | "title";
  onSortChange: (s: "added" | "title") => void;
  searchQuery: string;
  onSearchChange: (s: string) => void;
  syncStatus: SyncStatus | null;
  onRefresh: () => void;
  onMoviesRefetch: () => void;
}

export function Header({
  sortBy,
  onSortChange,
  searchQuery,
  onSearchChange,
  syncStatus,
  onRefresh,
  onMoviesRefetch,
}: HeaderProps) {
  // Running if either phase is active
  const isRunning =
    syncStatus?.structural_status === "running" ||
    syncStatus?.enrich_status === "running";

  const prevStructural = useRef(syncStatus?.structural_status);
  const inputRef = useRef<HTMLInputElement>(null);
  const [localSearch, setLocalSearch] = useState(searchQuery);
  const debounceRef = useRef<ReturnType<typeof setTimeout> | null>(null);
  const searchParams = useSearchParams();
  const isDev = searchParams.get("developer") === "true";

  // Refetch movies when structural sync transitions running → completed
  useEffect(() => {
    if (
      prevStructural.current === "running" &&
      syncStatus?.structural_status === "completed"
    ) {
      onMoviesRefetch();
    }
    prevStructural.current = syncStatus?.structural_status;
  }, [syncStatus?.structural_status, onMoviesRefetch]);

  // Cleanup debounce on unmount
  useEffect(() => {
    return () => {
      if (debounceRef.current) clearTimeout(debounceRef.current);
    };
  }, []);

  const handleSearch = useCallback(
    (value: string) => {
      setLocalSearch(value);
      if (debounceRef.current) clearTimeout(debounceRef.current);
      debounceRef.current = setTimeout(() => onSearchChange(value), 280);
    },
    [onSearchChange],
  );

  // '/' focuses search; Escape blurs
  useEffect(() => {
    const handler = (e: KeyboardEvent) => {
      const tag = (e.target as HTMLElement).tagName;
      if (e.key === "/" && tag !== "INPUT" && tag !== "TEXTAREA") {
        e.preventDefault();
        inputRef.current?.focus();
      }
      if (e.key === "Escape") inputRef.current?.blur();
    };
    window.addEventListener("keydown", handler);
    return () => window.removeEventListener("keydown", handler);
  }, []);

  return (
    <header className="sticky top-0 z-40 bg-[#0a0a0a]/95 backdrop-blur-sm border-b border-zinc-800/50">
      <div className="flex items-center gap-3 px-5 h-11">
        <SortDropdown sortBy={sortBy} onSortChange={onSortChange} />

        <div className="flex-1" />

        {/* Search */}
        <div className="relative w-64">
          <input
            ref={inputRef}
            value={localSearch}
            onChange={(e) => handleSearch(e.target.value)}
            placeholder="Search"
            className="w-full text-[13px] bg-zinc-900/60 text-zinc-200 placeholder:text-zinc-600 rounded-md px-3 py-1.5 outline-none focus:bg-zinc-900 focus:placeholder:text-zinc-500 transition-colors border border-transparent focus:border-zinc-700"
          />
          {!localSearch && (
            <kbd className="absolute right-2.5 top-1/2 -translate-y-1/2 text-[10px] text-zinc-700 font-mono border border-zinc-800 px-1 py-0.5 rounded pointer-events-none select-none">
              /
            </kbd>
          )}
        </div>

        {/* Sync — developer mode only (?developer=true) */}
        {isDev && (
          <button
            onClick={onRefresh}
            disabled={isRunning}
            title="Refresh library"
            className="text-zinc-600 hover:text-zinc-300 disabled:opacity-30 transition-colors"
          >
            <RotateCcw
              className={`w-[14px] h-[14px] ${isRunning ? "animate-spin" : ""}`}
              strokeWidth={1.5}
            />
          </button>
        )}
      </div>

      {isRunning && (
        <div className="h-px bg-gradient-to-r from-transparent via-zinc-600 to-transparent animate-pulse" />
      )}
    </header>
  );
}

function SortDropdown({
  sortBy,
  onSortChange,
}: {
  sortBy: "added" | "title";
  onSortChange: (s: "added" | "title") => void;
}) {
  const [open, setOpen] = useState(false);
  const ref = useRef<HTMLDivElement>(null);

  useEffect(() => {
    const handler = (e: MouseEvent) => {
      if (ref.current && !ref.current.contains(e.target as Node)) setOpen(false);
    };
    document.addEventListener("mousedown", handler);
    return () => document.removeEventListener("mousedown", handler);
  }, []);

  const label = sortBy === "added" ? "Recent" : "A–Z";

  return (
    <div ref={ref} className="relative shrink-0">
      <button
        onClick={() => setOpen((o) => !o)}
        className="flex items-center gap-1 text-[12px] text-zinc-500 hover:text-zinc-300 transition-colors"
      >
        {label}
        <ChevronDown
          className={`w-3 h-3 transition-transform ${open ? "rotate-180" : ""}`}
          strokeWidth={1.5}
        />
      </button>

      {open && (
        <div className="absolute left-0 top-full mt-1.5 bg-zinc-900 border border-zinc-800 rounded-md overflow-hidden shadow-xl z-50 w-32">
          <DropdownItem
            label="Recent"
            active={sortBy === "added"}
            onClick={() => { onSortChange("added"); setOpen(false); }}
          />
          <DropdownItem
            label="A–Z"
            active={sortBy === "title"}
            onClick={() => { onSortChange("title"); setOpen(false); }}
          />
        </div>
      )}
    </div>
  );
}

function DropdownItem({
  label,
  active,
  onClick,
}: {
  label: string;
  active: boolean;
  onClick: () => void;
}) {
  return (
    <button
      onClick={onClick}
      style={{ color: active ? "#f4f4f5" : "#a1a1aa" }}
      className="w-full text-left px-3 py-2 text-[12px] hover:bg-zinc-800/60"
    >
      {label}
    </button>
  );
}
