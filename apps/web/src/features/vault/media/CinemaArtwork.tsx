"use client";

import { useState } from "react";
import type { Media } from "../lib/queries";

const ARTWORK_WIDTH = 1280;
const ARTWORK_HEIGHT = 720;
const WSRV_PROXIED_HOSTS = new Set(["assets.fanart.tv", "image.tmdb.org"]);
const FALLBACK_ARTWORK_STYLE = {
  background: "linear-gradient(145deg, #232328 0%, #111114 75%, #070709 100%)",
} as const;

function toOptimizedArtworkUrl(rawUrl: string): string | null {
  try {
    const parsed = new URL(rawUrl);
    if (parsed.protocol !== "https:" || !WSRV_PROXIED_HOSTS.has(parsed.hostname)) {
      return null;
    }
    return `https://wsrv.nl/?url=${encodeURIComponent(rawUrl)}&w=960&we&output=webp&q=85`;
  } catch {
    return null;
  }
}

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
  const [proxyFailedFor, setProxyFailedFor] = useState<string | null>(null);
  const [failedSrc, setFailedSrc] = useState<string | null>(null);
  const [failedLogoUrl, setFailedLogoUrl] = useState<string | null>(null);

  const originSrc = media.backdropUrl ?? undefined;
  const proxiedSrc = originSrc ? toOptimizedArtworkUrl(originSrc) : null;
  const usingProxy = Boolean(proxiedSrc && proxyFailedFor !== originSrc);
  const src = usingProxy && proxiedSrc ? proxiedSrc : originSrc;
  const failed = originSrc != null && failedSrc === originSrc;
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
            if (usingProxy && originSrc) {
              setProxyFailedFor(originSrc);
            } else if (originSrc) {
              setFailedSrc(originSrc);
            }
          }}
        />
        {!decorative && (logoUrl || showTitleOverlay) && (
          <>
            <div className="cinema-card-scrim" aria-hidden="true" />
            <div className="cinema-card-logo-wrap" aria-hidden="true">
              {logoUrl && !logoFailed ? (
                /* eslint-disable-next-line @next/next/no-img-element */
                <img
                  src={logoUrl}
                  alt=""
                  loading={eager ? "eager" : "lazy"}
                  decoding="async"
                  className="cinema-card-logo"
                  onError={() => setFailedLogoUrl(logoUrl)}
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
