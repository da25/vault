"use client";

import { useEffect, useRef, useState } from "react";
import Image from "next/image";
import { motion, AnimatePresence } from "framer-motion";
import { useQuery } from "@tanstack/react-query";
import { X } from "lucide-react";
import YouTube, { YouTubeEvent } from "react-youtube";
import { fetchVersions, play } from "@/lib/api";
import type { MovieRead } from "@/types/movies";

interface TrailerCardProps {
  movie: MovieRead;
  isSelected: boolean;
  isOtherSelected: boolean;  // another card is expanded
  rowIndex: number;
  colIndex: number;
  totalRows: number;
  totalCols: number;
  onSelect: () => void;
  onClose: () => void;
}

export function TrailerCard({
  movie, isSelected, isOtherSelected, rowIndex, colIndex, totalRows, totalCols, onSelect, onClose,
}: TrailerCardProps) {
  // Refs persist across open/close since TrailerCard stays mounted
  const playerRef = useRef<ReturnType<YouTubeEvent["target"]["constructor"]> | null>(null);
  const intervalRef = useRef<ReturnType<typeof setInterval> | null>(null);
  const savedTimeRef = useRef<number>(0);

  // Clean up interval on unmount
  useEffect(() => {
    return () => {
      if (intervalRef.current) clearInterval(intervalRef.current);
    };
  }, []);

  function getExpandedPosition(): string {
    const parts: string[] = [];
    if (rowIndex === 0) parts.push("top-0 translate-y-0");
    else if (rowIndex === totalRows - 1) parts.push("top-auto bottom-0 translate-y-0");
    else parts.push("top-1/2 -translate-y-1/2");
    if (colIndex === 0) parts.push("left-0 translate-x-0");
    else if (colIndex === totalCols - 1) parts.push("left-auto right-0 translate-x-0");
    else parts.push("left-1/2 -translate-x-1/2");
    return parts.join(" ");
  }

  const expandedClasses = `absolute z-[60] w-[175%] shadow-2xl shadow-black/80 ring-1 ring-zinc-700 rounded-sm overflow-hidden ${getExpandedPosition()}`;

  return (
    <div className="relative w-full group">

      {/* Normal card — always visible underneath */}
      <div
        className={`relative w-full overflow-hidden bg-zinc-900 cursor-pointer rounded-sm transition-all duration-300 ${
          isOtherSelected
            ? "opacity-75 grayscale-[25%] blur-[2px] group-hover:opacity-100 group-hover:grayscale-0 group-hover:blur-none"
            : ""
        }`}
        style={{ aspectRatio: "16/9" }}
        onClick={!isSelected ? onSelect : undefined}
      >
        <CardThumbnail movie={movie} />
      </div>

      {/* Expanded card — floats over via AnimatePresence, exit animates cleanly */}
      <AnimatePresence>
        {isSelected && (
          <motion.div
            className={expandedClasses}
            initial={{ opacity: 0, scale: 0.96 }}
            animate={{ opacity: 1, scale: 1 }}
            exit={{ opacity: 0, scale: 0.96 }}
            transition={{ duration: 0.18, ease: [0.25, 0.46, 0.45, 0.94] }}
          >
            <ExpandedView
              movie={movie}
              onClose={onClose}
              playerRef={playerRef}
              intervalRef={intervalRef}
              savedTimeRef={savedTimeRef}
            />
          </motion.div>
        )}
      </AnimatePresence>
    </div>
  );
}

// ── Sub-components at module scope ─────────────────────────────────────────────

function CardThumbnail({ movie }: { movie: MovieRead }) {
  const cardImage = movie.fanart_thumb_url;

  return (
    <div className="relative w-full aspect-video bg-zinc-900">
      {cardImage ? (
        <Image
          src={cardImage}
          alt={movie.title}
          fill
          sizes="33vw"
          className="object-cover"
          loading="lazy"
        />
      ) : (
        <BackdropFallback title={movie.title} />
      )}
    </div>
  );
}

function BackdropFallback({ title }: { title: string }) {
  return (
    <div className="absolute inset-0 bg-gradient-to-br from-zinc-800 to-zinc-950 flex items-end p-3">
      <p className="text-[13px] font-medium text-zinc-400 line-clamp-2">{title}</p>
    </div>
  );
}

interface ExpandedViewProps {
  movie: MovieRead;
  onClose: () => void;
  playerRef: React.MutableRefObject<unknown>;
  intervalRef: React.MutableRefObject<ReturnType<typeof setInterval> | null>;
  savedTimeRef: React.MutableRefObject<number>;
}

function ExpandedView({ movie, onClose, playerRef, intervalRef, savedTimeRef }: ExpandedViewProps) {
  const { data: versions = [] } = useQuery({
    queryKey: ["versions", movie.movie_id],
    queryFn: () => fetchVersions(movie.movie_id),
    staleTime: Infinity,
  });
  // Mask the initial YouTube play button for ~1.5s after opening
  const [masking, setMasking] = useState(true);
  useEffect(() => {
    const t = setTimeout(() => setMasking(false), 1500);
    return () => clearTimeout(t);
  }, []);

  const runtime = movie.runtime
    ? `${Math.floor(movie.runtime / 60)}h ${movie.runtime % 60}m`
    : null;

  const handlePlay = async (streamUrl: string) => {
    await play({ items: [{ title: movie.title, url: streamUrl }] });
  };

  const handlePlayerReady = (e: YouTubeEvent) => {
    playerRef.current = e.target;
  };

  const handleStateChange = (e: YouTubeEvent) => {
    if (e.data === 1) {
      // Playing — start tracking time
      if (!intervalRef.current) {
        intervalRef.current = setInterval(() => {
          const p = playerRef.current as { getCurrentTime?: () => number } | null;
          if (p?.getCurrentTime) {
            savedTimeRef.current = p.getCurrentTime();
          }
        }, 1000);
      }
    } else {
      // Paused/ended
      if (intervalRef.current) {
        clearInterval(intervalRef.current);
        intervalRef.current = null;
      }
      const p = playerRef.current as { getCurrentTime?: () => number; seekTo?: (t: number, a: boolean) => void; playVideo?: () => void } | null;
      if (p?.getCurrentTime) {
        savedTimeRef.current = p.getCurrentTime();
      }
      // State 0 = ended → loop: seek to beginning and replay
      if (e.data === 0 && p?.seekTo && p?.playVideo) {
        savedTimeRef.current = 0;
        p.seekTo(0, true);
        p.playVideo();
      }
    }
  };

  const ytOpts = {
    width: "100%",
    height: "100%",
    playerVars: {
      autoplay:       1 as const,
      controls:       0 as const,
      disablekb:      1 as const,
      fs:             0 as const,
      iv_load_policy: 3 as const,
      rel:            0 as const,
      modestbranding: 1 as const,
      showinfo:       0 as const,
      cc_load_policy: 0 as const,
      start: Math.floor(savedTimeRef.current),
    },
  };

  return (
    <div className="w-full bg-black relative" style={{ aspectRatio: "16/9" }}>

      {/* Video — fills the entire expanded card */}
      {movie.youtube_trailer_key ? (
        <>
          <YouTube
            videoId={movie.youtube_trailer_key}
            opts={ytOpts}
            className="absolute pointer-events-none"
            iframeClassName="w-full h-full"
            style={{ top: "-56px", left: 0, width: "100%", height: "calc(100% + 112px)" }}
            onReady={handlePlayerReady}
            onStateChange={handleStateChange}
          />
          {/* Overlay — blocks all mouse events; briefly black to mask YouTube's initial pause button */}
          <div
            className="absolute inset-0 z-10 transition-colors duration-700"
            style={{
              pointerEvents: "all",
              background: masking ? "rgba(0,0,0,0.88)" : "transparent",
            }}
          />
        </>
      ) : (
        movie.fanart_thumb_url || movie.backdrop_url ? (
          <Image
            src={(movie.fanart_thumb_url || movie.backdrop_url)!}
            alt={movie.title}
            fill sizes="60vw"
            className="object-cover opacity-50"
          />
        ) : null
      )}

      {/* TOP — name · year + close button */}
      <div className="absolute top-0 left-0 right-0 z-20 flex items-start justify-between px-5 pt-4 pb-12"
           style={{ background: "linear-gradient(to bottom, rgba(0,0,0,0.72) 0%, transparent 100%)" }}>

        <p className="text-[16px] font-semibold text-white leading-snug">
          {movie.title}
          {movie.year && <span className="text-white/55 font-normal"> · {movie.year}</span>}
        </p>

        <button
          onClick={onClose}
          className="group/close shrink-0 ml-4 mt-0.5 text-white/60 hover:text-white transition-colors"
          title="Close"
        >
          <span className="flex items-center justify-center w-8 h-8 rounded-md group-hover/close:bg-white/15 group-hover/close:backdrop-blur-md transition-all">
            <X className="w-4.5 h-4.5" strokeWidth={1.5} style={{ width: 18, height: 18 }} />
          </span>
        </button>
      </div>

      {/* BOTTOM — version buttons */}
      <div className="absolute bottom-0 left-0 right-0 z-20 flex items-center gap-2 px-5 pt-12 pb-4"
           style={{ background: "linear-gradient(to top, rgba(0,0,0,0.72) 0%, transparent 100%)" }}>
        {versions.slice(0, 4).map((v: Record<string, unknown>) => {
          const entryId = v.entry_id as number;
          const streamUrl = (v.stream_url as string) || `/api/stream/${entryId}`;
          const gb = v.file_size ? ((v.file_size as number) / 1073741824).toFixed(0) : null;
          const label = [v.quality, gb ? `${gb}G` : null].filter(Boolean).join(" ") || "Play";
          return (
            <button key={entryId} onClick={() => handlePlay(streamUrl)}
              className="text-[12px] px-3 py-1.5 rounded-md bg-white/15 text-white/85 hover:bg-white/25 transition-colors flex items-center gap-1.5 backdrop-blur-sm">
              <svg viewBox="0 0 24 24" className="w-2.5 h-2.5 fill-current shrink-0"><path d="M8 5v14l11-7z"/></svg>
              {label}
            </button>
          );
        })}
      </div>
    </div>
  );
}
