"use client";

import { Bookmark, Eye } from "lucide-react";
import { useVaultShell } from "../shell/VaultShellContext";
import { useWatchStatus } from "../lib/useWatchStatus";
import type { MediaDetailWatchStatus } from "@/lib/api/vault.schemas";
import { MediaControlButton } from "./MediaControlButton";

export function WatchStatusToggles({
  mediaId,
  status,
  sound,
  variant,
  tabIndex,
  onError,
}: {
  mediaId: string;
  status: MediaDetailWatchStatus;
  sound: boolean;
  variant: "hero" | "dock" | "stage";
  tabIndex?: number;
  onError?: (err: unknown) => void;
}) {
  const { watchlistAccount } = useVaultShell();
  const { inWatchlist, watched, isPending, toggle } = useWatchStatus(
    mediaId,
    status,
    sound,
    onError,
  );

  if (watchlistAccount?.status !== "ACTIVE") return null;

  if (variant === "dock") {
    return (
      <div className="flex shrink-0 items-center gap-1.5">
        <button
          type="button"
          tabIndex={tabIndex}
          disabled={isPending}
          aria-pressed={inWatchlist}
          aria-label={inWatchlist ? "Remove from Watchlist" : "Add to Watchlist"}
          title={inWatchlist ? "In Watchlist" : "Add to Watchlist"}
          onClick={() => toggle(inWatchlist ? "NONE" : "PLAN_TO_WATCH")}
          className="dock-icon-btn"
        >
          <Bookmark size={13} fill={inWatchlist ? "currentColor" : "none"} aria-hidden="true" />
        </button>

        <button
          type="button"
          tabIndex={tabIndex}
          disabled={isPending}
          aria-pressed={watched}
          aria-label={watched ? "Mark as unwatched" : "Mark as watched"}
          title={watched ? "Watched" : "Mark as Watched"}
          onClick={() => toggle(watched ? "NONE" : "WATCHED")}
          className={`dock-icon-btn ${watched ? "!border-emerald-400/40 !text-emerald-300" : ""}`}
        >
          <Eye size={13} aria-hidden="true" />
        </button>
      </div>
    );
  }

  return (
    <div className="flex shrink-0 items-center gap-2">
      <MediaControlButton
        tier="glass"
        tabIndex={tabIndex}
        disabled={isPending}
        active={inWatchlist}
        aria-pressed={inWatchlist}
        aria-label={inWatchlist ? "Remove from Watchlist" : "Add to Watchlist"}
        title={inWatchlist ? "In Watchlist" : "Add to Watchlist"}
        onClick={() => toggle(inWatchlist ? "NONE" : "PLAN_TO_WATCH")}
      >
        <Bookmark size={15} fill={inWatchlist ? "currentColor" : "none"} aria-hidden="true" />
      </MediaControlButton>

      <MediaControlButton
        tier="glass"
        tabIndex={tabIndex}
        disabled={isPending}
        emerald={watched}
        aria-pressed={watched}
        aria-label={watched ? "Mark as unwatched" : "Mark as watched"}
        title={watched ? "Watched" : "Mark as Watched"}
        onClick={() => toggle(watched ? "NONE" : "WATCHED")}
      >
        <Eye size={15} aria-hidden="true" />
      </MediaControlButton>
    </div>
  );
}
