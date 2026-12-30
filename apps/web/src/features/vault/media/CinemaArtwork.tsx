"use client";

import type { MoviePresentation } from "../lib/queries";
import {
  ArtworkImage,
  CARD_BACKDROP_ARTWORK,
  CARD_BACKDROP_SIZES,
  CARD_LOGO_ARTWORK,
  CARD_LOGO_SIZES,
  DECORATIVE_GLOW_ARTWORK,
} from "./ArtworkImage";

const ARTWORK_WIDTH = 1280;
const ARTWORK_HEIGHT = 720;
const LOGO_WIDTH = 320;
const LOGO_HEIGHT = 124;
const FALLBACK_ARTWORK_STYLE = {
  background: "linear-gradient(145deg, #232328 0%, #111114 75%, #070709 100%)",
} as const;

/** Pure 16:9 artwork with wsrv.nl WebP optimization, automatic origin fallback, and gradient fallback. */
export function CinemaArtwork({
  media,
  logoUrl,
  showTitleOverlay = false,
  decorative = false,
  eager = false,
  priority,
}: {
  media: MoviePresentation;
  logoUrl?: string | null;
  showTitleOverlay?: boolean;
  decorative?: boolean;
  eager?: boolean;
  priority?: "high" | "low";
}) {
  return (
    <ArtworkImage
      src={media.backdropUrl}
      artwork={decorative ? DECORATIVE_GLOW_ARTWORK : CARD_BACKDROP_ARTWORK}
      sizes={decorative ? undefined : CARD_BACKDROP_SIZES}
      alt={decorative ? "" : media.title}
      width={ARTWORK_WIDTH}
      height={ARTWORK_HEIGHT}
      loading={eager ? "eager" : "lazy"}
      fetchPriority={decorative ? "low" : priority}
      className="cinema-card-art"
      fallback={
        <div className="cinema-card-art flex items-end p-3.5" style={FALLBACK_ARTWORK_STYLE}>
          <span className="text-sm font-medium text-white/80">{media.title}</span>
        </div>
      }
    >
      {!decorative && (logoUrl || showTitleOverlay) && (
        <>
          <div className="cinema-card-scrim" aria-hidden="true" />
          <div className="cinema-card-logo-wrap" aria-hidden="true">
            <ArtworkImage
              src={logoUrl}
              artwork={CARD_LOGO_ARTWORK}
              sizes={CARD_LOGO_SIZES}
              alt=""
              width={LOGO_WIDTH}
              height={LOGO_HEIGHT}
              loading={eager ? "eager" : "lazy"}
              className="cinema-card-logo"
              fallback={<span className="cinema-card-title-fallback">{media.title}</span>}
            />
          </div>
        </>
      )}
    </ArtworkImage>
  );
}
