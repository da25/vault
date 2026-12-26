"use client";

import { useState } from "react";
import { Check } from "lucide-react";
import { AnimatePresence, motion } from "motion/react";
import type { Media } from "../lib/queries";
import { CinemaArtwork } from "./CinemaArtwork";

export function MediaCard({
  media,
  logoUrl,
  showTitleOverlay = false,
  eager,
  priority,
  isOpen,
  registerRef,
  onToggleOpen,
}: {
  media: Media;
  logoUrl?: string | null;
  showTitleOverlay?: boolean;
  eager: boolean;
  priority?: "high";
  isOpen: boolean;
  registerRef: (id: string, el: HTMLButtonElement | null) => void;
  onToggleOpen: (id: string, isOpen: boolean) => void;
}) {
  const [hovered, setHovered] = useState(false);
  const showBacklight = hovered && !isOpen;
  const setRef = (el: HTMLButtonElement | null) => registerRef(media.id, el);

  return (
    <div className="cinema-slot">
      <AnimatePresence>
        {showBacklight && (
          <motion.div
            key={`glow-${media.id}`}
            className="cinema-card-glow"
            aria-hidden="true"
            initial={{ opacity: 0 }}
            animate={{ opacity: 0.24 }}
            exit={{ opacity: 0 }}
            transition={{ duration: 0.24, ease: "easeOut" }}
          >
            <CinemaArtwork media={media} decorative />
          </motion.div>
        )}
      </AnimatePresence>
      <button
        ref={setRef}
        type="button"
        className="cinema-card"
        aria-label={media.title}
        aria-expanded={isOpen}
        onPointerEnter={() => setHovered(true)}
        onPointerLeave={() => setHovered(false)}
        onClick={() => onToggleOpen(media.id, isOpen)}
      >
        <CinemaArtwork
          media={media}
          logoUrl={logoUrl}
          showTitleOverlay={showTitleOverlay}
          eager={eager}
          priority={priority}
        />
        {media.watched && (
          <span className="cinema-card-watched" aria-label="Watched" title="Watched">
            <Check size={11} strokeWidth={2.5} aria-hidden="true" />
          </span>
        )}
      </button>
    </div>
  );
}
