"use client";

import { memo, useCallback, useState } from "react";
import { AnimatePresence, motion } from "motion/react";
import { CinemaArtwork } from "./CinemaArtwork";
import type { Media } from "./queries";

export const MediaCard = memo(function MediaCard({
  media,
  eager,
  priority,
  isOpen,
  registerRef,
  onToggleOpen,
}: {
  media: Media;
  eager: boolean;
  priority?: "high";
  isOpen: boolean;
  registerRef: (id: string, el: HTMLButtonElement | null) => void;
  onToggleOpen: (id: string, isOpen: boolean) => void;
}) {
  const [hovered, setHovered] = useState(false);
  const showBacklight = hovered && !isOpen;
  const setRef = useCallback(
    (el: HTMLButtonElement | null) => registerRef(media.id, el),
    [media.id, registerRef],
  );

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
            <CinemaArtwork media={media} lowRes priority="low" />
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
        <CinemaArtwork media={media} eager={eager} priority={priority} />
      </button>
    </div>
  );
});
