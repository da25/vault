"use client";

import { useState } from "react";
import { useQueryClient } from "@tanstack/react-query";
import { Bookmark, Check } from "lucide-react";
import {
  getGetMediaQueryKey,
  getListMediaInfiniteQueryKey,
  useUpdateWatchStatus,
} from "@/lib/api/vault";
import type { MediaDetailWatchStatus } from "@/lib/api/vault.schemas";
import { feedback } from "../lib/feedback";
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
  const client = useQueryClient();
  const [optimistic, setOptimistic] = useState<MediaDetailWatchStatus | null>(null);
  const current = optimistic ?? status;
  const inWatchlist = current === "PLAN_TO_WATCH";
  const watched = current === "WATCHED";

  const mutation = useUpdateWatchStatus({
    mutation: {
      onSuccess: async () => {
        await Promise.all([
          client.invalidateQueries({ queryKey: getGetMediaQueryKey(mediaId) }),
          client.invalidateQueries({ queryKey: getListMediaInfiniteQueryKey() }),
          client.invalidateQueries({ queryKey: ["watchlist"] }),
        ]);
        setOptimistic(null);
      },
      onError: (err) => {
        setOptimistic(null);
        onError?.(err);
      },
    },
  });

  function toggle(next: MediaDetailWatchStatus) {
    feedback(sound, next === "NONE" ? "close" : "open");
    setOptimistic(next);
    mutation.mutate({ id: mediaId, data: { status: next } });
  }

  if (variant === "dock") {
    return (
      <div className="flex shrink-0 items-center gap-1.5">
        <button
          type="button"
          tabIndex={tabIndex}
          disabled={mutation.isPending}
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
          disabled={mutation.isPending}
          aria-pressed={watched}
          aria-label={watched ? "Mark as unwatched" : "Mark as watched"}
          title={watched ? "Watched" : "Mark as Watched"}
          onClick={() => toggle(watched ? "NONE" : "WATCHED")}
          className={`dock-icon-btn ${watched ? "!border-emerald-400/40 !text-emerald-300" : ""}`}
        >
          <Check size={13} strokeWidth={2.4} aria-hidden="true" />
        </button>
      </div>
    );
  }

  return (
    <div className="flex shrink-0 items-center gap-2">
      <MediaControlButton
        tier="glass"
        tabIndex={tabIndex}
        disabled={mutation.isPending}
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
        disabled={mutation.isPending}
        emerald={watched}
        aria-pressed={watched}
        aria-label={watched ? "Mark as unwatched" : "Mark as watched"}
        title={watched ? "Watched" : "Mark as Watched"}
        onClick={() => toggle(watched ? "NONE" : "WATCHED")}
      >
        <Check size={15} strokeWidth={2.4} aria-hidden="true" />
      </MediaControlButton>
    </div>
  );
}
