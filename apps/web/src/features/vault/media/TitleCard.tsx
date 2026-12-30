"use client";

import { useState } from "react";
import Link from "next/link";
import { AnimatePresence, m } from "motion/react";
import { CinemaArtwork } from "./CinemaArtwork";

export interface TitleCardItem {
  id: string;
  title: string;
  backdropUrl?: string | null;
  logoUrl?: string | null;
}

/**
 * Canonical 16:9 Vault movie card used identically everywhere (Library, Watchlist, Recommended,
 * Similar, and future Home rails): wsrv.nl WebP optimization, automatic origin fallback,
 * transparent title logo overlay, backlit hover glow, stationary frame with 1.04x inner zoom,
 * and zero status badges.
 */
export function TitleCard({
  item,
  href,
  eager = false,
  priority,
  isOpen = false,
  registerRef,
  onIntent,
  onClick,
}: {
  item: TitleCardItem;
  href?: string;
  eager?: boolean;
  priority?: "high";
  isOpen?: boolean;
  registerRef?: (id: string, el: HTMLButtonElement | null) => void;
  onIntent?: () => void;
  onClick?: () => void;
}) {
  const [hovered, setHovered] = useState(false);
  const showBacklight = hovered && !isOpen;
  const artworkMedia = {
    id: item.id,
    type: "movie" as const,
    title: item.title,
    backdropUrl: item.backdropUrl ?? undefined,
    logoUrl: item.logoUrl ?? undefined,
    youtubeTrailerKey: undefined,
    connectionIds: [],
    watchStatus: "NONE" as const,
    watched: false,
    genres: [],
  };

  const artwork = (
    <CinemaArtwork
      media={artworkMedia}
      logoUrl={item.logoUrl}
      showTitleOverlay
      eager={eager}
      priority={priority}
    />
  );

  return (
    <div className="cinema-slot">
      <AnimatePresence>
        {showBacklight && (
          <m.div
            key={`glow-${item.id}`}
            className="cinema-card-glow"
            aria-hidden="true"
            initial={{ opacity: 0 }}
            animate={{ opacity: 0.38 }}
            exit={{ opacity: 0 }}
            transition={{ duration: 0.24, ease: "easeOut" }}
          >
            <CinemaArtwork media={artworkMedia} decorative />
          </m.div>
        )}
      </AnimatePresence>

      {href ? (
        <Link
          href={href}
          className="cinema-card no-underline"
          aria-label={item.title}
          onPointerEnter={() => {
            setHovered(true);
            onIntent?.();
          }}
          onFocus={onIntent}
          onPointerLeave={() => setHovered(false)}
          onClick={onClick}
        >
          {artwork}
        </Link>
      ) : (
        <button
          ref={registerRef ? (el) => registerRef(item.id, el) : undefined}
          type="button"
          className="cinema-card"
          aria-label={item.title}
          aria-expanded={isOpen}
          onPointerEnter={() => {
            setHovered(true);
            onIntent?.();
          }}
          onFocus={onIntent}
          onPointerLeave={() => setHovered(false)}
          onClick={onClick}
        >
          {artwork}
        </button>
      )}
    </div>
  );
}
