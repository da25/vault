"use client";

import { useState } from "react";
import Image from "next/image";
import { motion, AnimatePresence } from "framer-motion";
import type { MovieRead } from "@/types/movies";

interface MovieCardProps {
  movie: MovieRead;
  isQueued: boolean;
  visPos: number;
  onToggleQueue: (visPos: number, entryId: number, e: React.MouseEvent) => void;
  onPlay: (movie: MovieRead) => void;
}

export function MovieCard({ movie, isQueued, visPos, onToggleQueue, onPlay }: MovieCardProps) {
  const [hovered, setHovered] = useState(false);
  const hasPoster = Boolean(movie.poster);
  const initial = movie.title.charAt(0).toUpperCase();

  return (
    <motion.div
      className={`relative aspect-[2/3] rounded-md overflow-hidden bg-zinc-900 cursor-pointer select-none ${
        isQueued ? "ring-2 ring-white" : ""
      }`}
      onHoverStart={() => setHovered(true)}
      onHoverEnd={() => setHovered(false)}
      onClick={() => onPlay(movie)}
      animate={{ scale: hovered ? 1.03 : 1 }}
      transition={{ duration: 0.15, ease: "easeOut" }}
    >
      {/* Poster image */}
      {hasPoster ? (
        <Image
          src={movie.poster}
          alt={movie.title}
          fill
          sizes="(max-width: 640px) 50vw, (max-width: 768px) 33vw, (max-width: 1024px) 25vw, 17vw"
          className="object-cover"
          loading="lazy"
        />
      ) : (
        <PosterFallback initial={initial} />
      )}

      {/* Hover overlay */}
      <AnimatePresence>
        {hovered && (
          <motion.div
            className="absolute inset-0 flex flex-col justify-end"
            style={{
              background: "linear-gradient(to top, rgba(0,0,0,0.85) 0%, transparent 55%)",
            }}
            initial={{ opacity: 0 }}
            animate={{ opacity: 1 }}
            exit={{ opacity: 0 }}
            transition={{ duration: 0.15 }}
          >
            {/* Play button */}
            <PlayButton onClick={() => onPlay(movie)} />

            {/* Title / year */}
            <div className="p-3 pointer-events-none">
              <p className="text-[12px] font-medium text-white leading-tight line-clamp-2">
                {movie.title}
              </p>
              {movie.year && (
                <p className="text-[11px] text-white/50 mt-0.5">{movie.year}</p>
              )}
            </div>
          </motion.div>
        )}
      </AnimatePresence>

      {/* Queue toggle button — visible on hover or when queued */}
      <QueueButton
        isQueued={isQueued}
        visible={hovered || isQueued}
        onClick={(e) => onToggleQueue(visPos, movie.entry_id, e)}
      />
    </motion.div>
  );
}

// Module-level components (rule: rerender-no-inline-components)

function PosterFallback({ initial }: { initial: string }) {
  return (
    <div className="absolute inset-0 flex items-center justify-center bg-zinc-800">
      <span className="text-4xl font-light text-zinc-600">{initial}</span>
    </div>
  );
}

function PlayButton({ onClick }: { onClick: (e: React.MouseEvent) => void }) {
  return (
    <button
      className="absolute inset-0 flex items-center justify-center pointer-events-auto"
      onClick={(e) => {
        e.stopPropagation();
        onClick(e);
      }}
    >
      <div className="w-11 h-11 rounded-full bg-white/90 hover:bg-white flex items-center justify-center transition-transform hover:scale-110">
        <svg
          viewBox="0 0 24 24"
          className="w-4 h-4 fill-black ml-0.5"
        >
          <path d="M8 5v14l11-7z" />
        </svg>
      </div>
    </button>
  );
}

function QueueButton({
  isQueued,
  visible,
  onClick,
}: {
  isQueued: boolean;
  visible: boolean;
  onClick: (e: React.MouseEvent) => void;
}) {
  return (
    <button
      onClick={onClick}
      className={`absolute top-2 right-2 w-9 h-9 rounded-full flex items-center justify-center transition-all duration-150 z-10 border ${
        isQueued
          ? "bg-white border-white text-black opacity-100"
          : "bg-black/60 border-white/20 text-white/85 backdrop-blur-sm"
      } ${visible ? "opacity-100" : "opacity-0"}`}
      style={{ fontSize: isQueued ? "13px" : "20px", lineHeight: 0 }}
    >
      {isQueued ? "✓" : "+"}
    </button>
  );
}
