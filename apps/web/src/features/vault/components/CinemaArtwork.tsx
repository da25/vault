"use client";

import { useState } from "react";
import type { Media } from "../lib/queries";

const ARTWORK_WIDTH = 1280;
const ARTWORK_HEIGHT = 720;
const FALLBACK_ARTWORK_STYLE = {
  background: "linear-gradient(145deg, #232328 0%, #111114 75%, #070709 100%)",
} as const;

/** Pure 16:9 artwork with explicit fetch priority, intrinsic dimensions, and gradient fallback. */
export function CinemaArtwork({
  media,
  decorative = false,
  eager = false,
  priority,
}: {
  media: Media;
  decorative?: boolean;
  eager?: boolean;
  priority?: "high" | "low";
}) {
  const [failed, setFailed] = useState(false);
  const src = media.backdropUrl ?? undefined;

  if (src && !failed) {
    return (
      /* eslint-disable-next-line @next/next/no-img-element */
      <img
        src={src}
        alt={decorative ? "" : media.title}
        width={ARTWORK_WIDTH}
        height={ARTWORK_HEIGHT}
        loading={eager ? "eager" : "lazy"}
        fetchPriority={decorative ? "low" : priority}
        decoding="async"
        className="cinema-card-art"
        onError={() => setFailed(true)}
      />
    );
  }

  return (
    <div className="cinema-card-art flex items-end p-3.5" style={FALLBACK_ARTWORK_STYLE}>
      <span className="text-sm font-medium text-white/80">{media.title}</span>
    </div>
  );
}
