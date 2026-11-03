"use client";

import { useCallback, useEffect, useRef } from "react";
import { RefreshCw, Download } from "lucide-react";
import { Button } from "@/components/ui/button";
import { Input } from "@/components/ui/input";
import { Badge } from "@/components/ui/badge";
import type { SyncStatus } from "@/types/movies";

interface HeaderProps {
  count: number;
  sortBy: "added" | "title";
  onSortChange: (s: "added" | "title") => void;
  searchQuery: string;
  onSearchChange: (s: string) => void;
  syncStatus: SyncStatus | null;
  onSync: () => Promise<void>;
  onExtract: () => Promise<void>;
  onRefresh: () => void;
}

export function Header({
  count,
  sortBy,
  onSortChange,
  searchQuery,
  onSearchChange,
  syncStatus,
  onSync,
  onExtract,
  onRefresh,
}: HeaderProps) {
  const isRunning = syncStatus?.status === "running";
  const prevStatus = useRef(syncStatus?.status);

  // Refetch movies when sync transitions from running → completed
  useEffect(() => {
    if (prevStatus.current === "running" && syncStatus?.status === "completed") {
      onRefresh();
    }
    prevStatus.current = syncStatus?.status;
  }, [syncStatus?.status, onRefresh]);

  const handleSync = useCallback(async () => {
    await onSync();
  }, [onSync]);

  const handleExtract = useCallback(async () => {
    await onExtract();
  }, [onExtract]);

  return (
    <header className="sticky top-0 z-40 bg-[#0a0a0a]/95 backdrop-blur-sm border-b border-zinc-800">
      <div className="flex items-center justify-between px-6 py-4 gap-4">
        <div className="flex items-baseline gap-3 shrink-0">
          <h1 className="text-[15px] font-medium tracking-wide text-zinc-100">
            Films
          </h1>
          <span className="text-[13px] text-zinc-500">{count} films</span>
          {syncStatus?.added && syncStatus.added > 0 && (
            <Badge variant="secondary" className="text-[11px] bg-zinc-800 text-zinc-300">
              +{syncStatus.added} new
            </Badge>
          )}
        </div>

        <div className="flex items-center gap-2">
          {/* Sort toggle */}
          <div className="flex border border-zinc-800 rounded-md overflow-hidden">
            <SortButton
              label="Recent"
              active={sortBy === "added"}
              onClick={() => onSortChange("added")}
            />
            <SortButton
              label="A–Z"
              active={sortBy === "title"}
              onClick={() => onSortChange("title")}
            />
          </div>

          {/* Sync button */}
          <Button
            variant="ghost"
            size="sm"
            onClick={handleSync}
            disabled={isRunning}
            className="text-zinc-400 hover:text-zinc-100 h-8 px-3 gap-1.5"
            title="Sync from Real-Debrid"
          >
            <RefreshCw
              className={`w-3.5 h-3.5 ${isRunning ? "animate-spin" : ""}`}
            />
            <span className="text-[12px]">Sync</span>
          </Button>

          {/* Extract button */}
          <Button
            variant="ghost"
            size="sm"
            onClick={handleExtract}
            disabled={isRunning}
            className="text-zinc-400 hover:text-zinc-100 h-8 px-3 gap-1.5"
            title="Extract TMDB metadata for new entries"
          >
            <Download className="w-3.5 h-3.5" />
            <span className="text-[12px]">Extract</span>
          </Button>

          {/* Search */}
          <Input
            value={searchQuery}
            onChange={(e) => onSearchChange(e.target.value)}
            placeholder="Search"
            className="w-44 h-8 text-[13px] bg-transparent border-0 border-b border-zinc-700 rounded-none focus-visible:ring-0 focus-visible:border-zinc-400 placeholder:text-zinc-600"
          />
        </div>
      </div>

      {isRunning && (
        <div className="h-[2px] bg-zinc-800">
          <div className="h-full w-1/3 bg-zinc-400 animate-pulse" />
        </div>
      )}
    </header>
  );
}

// Defined at module scope — not inside Header (rule: rerender-no-inline-components)
function SortButton({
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
      className={`text-[12px] px-3 py-1.5 transition-colors ${
        active
          ? "bg-zinc-800 text-zinc-100"
          : "text-zinc-500 hover:text-zinc-300"
      }`}
    >
      {label}
    </button>
  );
}
