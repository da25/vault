"use client";

import { useState, type CSSProperties, type ReactNode } from "react";
import { resolveArtworkSources, type ArtworkOptions } from "../lib/artwork";

export const CARD_LOGO_ARTWORK: ArtworkOptions = { width: 480, trim: 10 };
export const HERO_BACKDROP_ARTWORK: ArtworkOptions = { width: 1600 };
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

  return (
    <>
      {/* eslint-disable-next-line @next/next/no-img-element */}
      <img
        src={activeSrc}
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
