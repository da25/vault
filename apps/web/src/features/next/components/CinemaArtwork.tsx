"use client";

import { memo, useState } from "react";
import type { VaultMovie } from "../data/mockCatalog";

function lowResBackdrop(url?: string): string | undefined {
  if (!url) return undefined;
  if (url.includes("assets.fanart.tv/fanart/")) {
    return url.replace("assets.fanart.tv/fanart/", "assets.fanart.tv/preview/");
  }
  return url.replace(/\/t\/p\/w\d+\//, "/t/p/w300/");
}

/** Pure 16:9 artwork with explicit fetch priority, intrinsic dimensions, and gradient fallback. */
export const CinemaArtwork = memo(function CinemaArtwork({
  movie,
  lowRes = false,
  eager = false,
  priority,
}: {
  movie: VaultMovie;
  lowRes?: boolean;
  eager?: boolean;
  priority?: "high" | "low";
}) {
  const [failed, setFailed] = useState(false);
  const src = lowRes ? lowResBackdrop(movie.backdropUrl) : movie.backdropUrl;

  if (src && !failed) {
    return (
      /* eslint-disable-next-line @next/next/no-img-element */
      <img
        src={src}
        alt={lowRes ? "" : movie.title}
        width={1280}
        height={720}
        loading={eager ? "eager" : "lazy"}
        fetchPriority={priority}
        decoding="async"
        className="cinema-card-art"
        onError={() => setFailed(true)}
      />
    );
  }

  return (
    <div
      className="cinema-card-art flex items-end p-3.5"
      style={{
        background: "linear-gradient(145deg, #232328 0%, #111114 75%, #070709 100%)",
      }}
    >
      <span className="text-sm font-medium text-white/80">{movie.title}</span>
    </div>
  );
});
