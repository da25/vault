"use client";

import { memo, useCallback, useState } from "react";
import { AnimatePresence, motion } from "motion/react";
import type { VaultMovie } from "../data/mockCatalog";
import { CinemaArtwork } from "./CinemaArtwork";

export const MediaCard = memo(function MediaCard({
  movie,
  eager,
  priority,
  isOpen,
  registerRef,
  onToggleOpen,
}: {
  movie: VaultMovie;
  eager: boolean;
  priority?: "high";
  isOpen: boolean;
  registerRef: (id: string, el: HTMLButtonElement | null) => void;
  onToggleOpen: (id: string, isOpen: boolean) => void;
}) {
  const [hovered, setHovered] = useState(false);
  const showBacklight = hovered && !isOpen;
  const setRef = useCallback(
    (el: HTMLButtonElement | null) => registerRef(movie.id, el),
    [movie.id, registerRef],
  );

  return (
    <div className="cinema-slot">
      <AnimatePresence>
        {showBacklight && (
          <motion.div
            key={`glow-${movie.id}`}
            className="cinema-card-glow"
            aria-hidden="true"
            initial={{ opacity: 0 }}
            animate={{ opacity: 0.24 }}
            exit={{ opacity: 0 }}
            transition={{ duration: 0.24, ease: "easeOut" }}
          >
            <CinemaArtwork movie={movie} lowRes priority="low" />
          </motion.div>
        )}
      </AnimatePresence>
      <button
        ref={setRef}
        type="button"
        className="cinema-card"
        aria-label={movie.title}
        aria-expanded={isOpen}
        onPointerEnter={() => setHovered(true)}
        onPointerLeave={() => setHovered(false)}
        onClick={() => onToggleOpen(movie.id, isOpen)}
      >
        <CinemaArtwork movie={movie} eager={eager} priority={priority} />
      </button>
    </div>
  );
});
