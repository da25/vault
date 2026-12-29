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
      onSuccess: () => {
        void client.invalidateQueries({ queryKey: getGetMediaQueryKey(mediaId) });
        void client.invalidateQueries({ queryKey: getListMediaInfiniteQueryKey() });
        void client.invalidateQueries({ queryKey: ["watchlist"] });
      },
      onError: (err) => {
        setOptimistic(null);
        onError?.(err);
      },
      onSettled: () => {
        setOptimistic(null);
      },
    },
  });

  function toggle(next: MediaDetailWatchStatus) {
    feedback(sound, next === "NONE" ? "close" : "open");
    setOptimistic(next);
    mutation.mutate({ id: mediaId, data: { status: next } });
  }

  const bookmarkClass =
    variant === "dock"
      ? "dock-icon-btn cursor-pointer"
      : `grid h-10 w-10 cursor-pointer place-items-center rounded-full border backdrop-blur-md transition active:scale-[0.95] ${
          inWatchlist
            ? "border-white/30 bg-white/[0.18] text-white"
            : "border-white/12 bg-white/[0.06] text-white/65 hover:border-white/25 hover:bg-white/[0.12] hover:text-white"
        }`;

  const watchedClass =
    variant === "dock"
      ? `dock-icon-btn cursor-pointer ${watched ? "!border-emerald-400/40 !text-emerald-300" : ""}`
      : `grid h-10 w-10 cursor-pointer place-items-center rounded-full border backdrop-blur-md transition active:scale-[0.95] ${
          watched
            ? "border-emerald-400/45 bg-emerald-400/15 text-emerald-300"
            : "border-white/12 bg-white/[0.06] text-white/65 hover:border-white/25 hover:bg-white/[0.12] hover:text-white"
        }`;

  const iconSize = variant === "dock" ? 13 : 16;

  return (
    <div className="flex shrink-0 items-center gap-2">
      <button
        type="button"
        tabIndex={tabIndex}
        disabled={mutation.isPending}
        aria-pressed={inWatchlist}
        aria-label={inWatchlist ? "Remove from Watchlist" : "Add to Watchlist"}
        title={inWatchlist ? "In Watchlist" : "Add to Watchlist"}
        onClick={() => toggle(inWatchlist ? "NONE" : "PLAN_TO_WATCH")}
        className={bookmarkClass}
      >
        <Bookmark size={iconSize} fill={inWatchlist ? "currentColor" : "none"} />
      </button>

      <button
        type="button"
        tabIndex={tabIndex}
        disabled={mutation.isPending}
        aria-pressed={watched}
        aria-label={watched ? "Mark as unwatched" : "Mark as watched"}
        title={watched ? "Watched" : "Mark as Watched"}
        onClick={() => toggle(watched ? "NONE" : "WATCHED")}
        className={watchedClass}
      >
        <Check size={iconSize} strokeWidth={2.4} />
      </button>
    </div>
  );
}
