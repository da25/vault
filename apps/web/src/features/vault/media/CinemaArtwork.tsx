"use client";

import { useState } from "react";
import { resolveArtworkSources } from "../lib/artwork";
import type { Media } from "../lib/queries";

const ARTWORK_WIDTH = 1280;
const ARTWORK_HEIGHT = 720;
const LOGO_WIDTH = 320;
const LOGO_HEIGHT = 124;
const LOGO_PROXY_WIDTH = 480;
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
  media: Media;
  logoUrl?: string | null;
  showTitleOverlay?: boolean;
  decorative?: boolean;
  eager?: boolean;
  priority?: "high" | "low";
}) {
  const [primaryFailedFor, setPrimaryFailedFor] = useState<string | null>(null);
  const [failedSrc, setFailedSrc] = useState<string | null>(null);
  const [logoPrimaryFailedFor, setLogoPrimaryFailedFor] = useState<string | null>(null);
  const [failedLogoUrl, setFailedLogoUrl] = useState<string | null>(null);

  const rawSrc = media.backdropUrl ?? undefined;
  const resolved = rawSrc ? resolveArtworkSources(rawSrc) : null;
  const usingFallback = Boolean(resolved?.fallback && rawSrc && primaryFailedFor === rawSrc);
  const src = resolved
    ? usingFallback
      ? (resolved.fallback ?? undefined)
      : resolved.primary
    : undefined;
  const failed = rawSrc != null && failedSrc === rawSrc;

  const resolvedLogo = logoUrl
    ? resolveArtworkSources(logoUrl, { width: LOGO_PROXY_WIDTH, trim: 10 })
    : null;
  const usingLogoFallback = Boolean(
    resolvedLogo?.fallback && logoUrl && logoPrimaryFailedFor === logoUrl,
  );
  const logoSrc = resolvedLogo
    ? usingLogoFallback
      ? (resolvedLogo.fallback ?? undefined)
      : resolvedLogo.primary
    : undefined;
  const logoFailed = logoUrl != null && failedLogoUrl === logoUrl;

  if (src && !failed) {
    return (
      <>
        {/* eslint-disable-next-line @next/next/no-img-element */}
        <img
          src={src}
          alt={decorative ? "" : media.title}
          width={ARTWORK_WIDTH}
          height={ARTWORK_HEIGHT}
          loading={eager ? "eager" : "lazy"}
          fetchPriority={decorative ? "low" : priority}
          decoding="async"
          className="cinema-card-art"
          onError={() => {
            if (!usingFallback && resolved?.fallback && rawSrc) {
              setPrimaryFailedFor(rawSrc);
            } else if (rawSrc) {
              setFailedSrc(rawSrc);
            }
          }}
        />
        {!decorative && (logoUrl || showTitleOverlay) && (
          <>
            <div className="cinema-card-scrim" aria-hidden="true" />
            <div className="cinema-card-logo-wrap" aria-hidden="true">
              {logoSrc && !logoFailed ? (
                /* eslint-disable-next-line @next/next/no-img-element */
                <img
                  src={logoSrc}
                  alt=""
                  width={LOGO_WIDTH}
                  height={LOGO_HEIGHT}
                  loading={eager ? "eager" : "lazy"}
                  decoding="async"
                  className="cinema-card-logo"
                  onError={() => {
                    if (!usingLogoFallback && resolvedLogo?.fallback && logoUrl) {
                      setLogoPrimaryFailedFor(logoUrl);
                    } else if (logoUrl) {
                      setFailedLogoUrl(logoUrl);
                    }
                  }}
                />
              ) : (
                <span className="cinema-card-title-fallback">{media.title}</span>
              )}
            </div>
          </>
        )}
      </>
    );
  }

  return (
    <div className="cinema-card-art flex items-end p-3.5" style={FALLBACK_ARTWORK_STYLE}>
      <span className="text-sm font-medium text-white/80">{media.title}</span>
    </div>
  );
}
