"use client";

import { ArrowUpRight } from "lucide-react";
import type { WatchlistMedia } from "../lib/watchlist";
import { PillScroller } from "../ui/PillScroller";

function formatRuntime(minutes: number): string {
  const hrs = Math.floor(minutes / 60);
  const mins = minutes % 60;
  if (hrs === 0) return `${mins}m`;
  if (mins === 0) return `${hrs}h`;
  return `${hrs}h ${mins}m`;
}

/** Pure presentational footer for `TrailerStage` on Watchlist items (zero hooks). */
export function WatchlistActionsBar({ item }: { item: WatchlistMedia }) {
  const hasMetadata = Boolean(item.year || item.runtimeMinutes || item.genres.length > 0);
  const itemCount = 1 + (item.imdbId ? 1 : 0) + (hasMetadata ? 1 : 0);

  return (
    <PillScroller label="Watchlist actions" itemCount={itemCount} className="w-full">
      <a
        href={item.simklUrl}
        target="_blank"
        rel="noreferrer"
        className="sym-pill no-underline"
        aria-label={`Open ${item.title} on Simkl`}
        title={`Open ${item.title} on Simkl`}
      >
        {/* eslint-disable-next-line @next/next/no-img-element */}
        <img src="/api/providers/simkl/logo" alt="Simkl" width={14} height={14} />
        {item.rating != null && <span className="text-white/85">★ {item.rating.toFixed(1)}</span>}
        <ArrowUpRight size={12} className="text-white/55" aria-hidden="true" />
      </a>
      {item.imdbId && (
        <a
          href={`https://debridmediamanager.com/movie/${item.imdbId}`}
          target="_blank"
          rel="noreferrer"
          className="sym-pill no-underline"
          aria-label={`Open ${item.title} on Debrid Media Manager`}
          title={`Open ${item.title} on Debrid Media Manager`}
        >
          {/* eslint-disable-next-line @next/next/no-img-element */}
          <img src="/logos/dmm.svg" alt="DMM" width={14} height={14} />
          <ArrowUpRight size={12} className="text-white/55" aria-hidden="true" />
        </a>
      )}
      {hasMetadata && (
        <span className="sym-pill pointer-events-none">
          {[
            item.year ? String(item.year) : null,
            item.runtimeMinutes ? formatRuntime(item.runtimeMinutes) : null,
            item.genres.slice(0, 2).join(" · ") || null,
          ]
            .filter(Boolean)
            .join(" · ")}
        </span>
      )}
    </PillScroller>
  );
}
