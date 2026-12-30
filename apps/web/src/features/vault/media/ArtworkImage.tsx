"use client";

import { useState, type CSSProperties, type ReactNode } from "react";
import { resolveArtworkSources, type ArtworkOptions } from "../lib/artwork";

export const CARD_BACKDROP_ARTWORK: ArtworkOptions = { width: 960, widths: [480, 720, 960] };
export const CARD_BACKDROP_SIZES = "(max-width: 639px) 100vw, (max-width: 1023px) 50vw, 33vw";
export const CARD_LOGO_ARTWORK: ArtworkOptions = { width: 480, trim: 10 };
export const HERO_BACKDROP_ARTWORK: ArtworkOptions = { width: 1600, widths: [800, 1280, 1600] };
export const HERO_BACKDROP_SIZES = "100vw";
export const HERO_LOGO_ARTWORK: ArtworkOptions = { width: 640, trim: 10 };
export const CAST_AVATAR_ARTWORK: ArtworkOptions = {
  width: 240,
  height: 320,
  fit: "cover",
  align: "attention",
  quality: 82,
};

/**
 * Single artwork primitive backed by wsrv.nl WebP optimization with automatic origin fallback.
 * Holds one minimal failure-step state (null on happy path) with zero effects or boolean sprawl.
 */
export function ArtworkImage({
  src,
  artwork,
  sizes,
  alt,
  width,
  height,
  loading,
  fetchPriority,
  decoding = "async",
  className,
  style,
  fallback = null,
  children,
}: {
  src?: string | null;
  artwork?: ArtworkOptions;
  sizes?: string;
  alt: string;
  width: number;
  height: number;
  loading?: "eager" | "lazy";
  fetchPriority?: "high" | "low" | "auto";
  decoding?: "async" | "sync" | "auto";
  className?: string;
  style?: CSSProperties;
  fallback?: ReactNode;
  children?: ReactNode;
}) {
  const [attempt, setAttempt] = useState<{ url: string; step: 1 | 2 } | null>(null);

  if (!src) return <>{fallback}</>;

  const resolved = resolveArtworkSources(src, artwork);
  const step = attempt?.url === src ? attempt.step : 0;
  const activeSrc = step === 0 ? resolved.primary : step === 1 ? resolved.fallback : null;

  if (!activeSrc) return <>{fallback}</>;

  const activeSrcSet = step === 0 ? resolved.srcSet : undefined;

  return (
    <>
      {/* eslint-disable-next-line @next/next/no-img-element */}
      <img
        src={activeSrc}
        srcSet={activeSrcSet}
        sizes={activeSrcSet ? sizes : undefined}
        alt={alt}
        width={width}
        height={height}
        loading={loading}
        fetchPriority={fetchPriority}
        decoding={decoding}
        className={className}
        style={style}
        onError={() => {
          setAttempt({ url: src, step: step === 0 && resolved.fallback ? 1 : 2 });
        }}
      />
      {children}
    </>
  );
}
