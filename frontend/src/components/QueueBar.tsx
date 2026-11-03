"use client";

import { Button } from "@/components/ui/button";
import type { MovieRead } from "@/types/movies";

interface QueueBarProps {
  queue: number[];
  movies: MovieRead[];
  onClear: () => void;
  onPlay: () => void;
}

export function QueueBar({ queue, movies, onClear, onPlay }: QueueBarProps) {
  const queuedMovies = queue
    .map((id) => movies.find((m) => m.entry_id === id))
    .filter((m): m is MovieRead => m !== undefined);

  const titles = queuedMovies.map((m) => m.title).join("  ·  ");

  return (
    <div
      className={`fixed bottom-0 left-0 right-0 z-50 border-t border-zinc-800 bg-[#0a0a0a]/90 backdrop-blur-xl transition-transform duration-300 ${
        queue.length > 0 ? "translate-y-0" : "translate-y-full"
      }`}
    >
      <div className="flex items-center gap-4 px-6 py-3.5">
        <div className="flex-1 min-w-0">
          <p className="text-[12px] text-zinc-400 truncate">
            <strong className="text-zinc-100 font-medium">{queue.length} selected</strong>
            {titles && (
              <>
                <span className="text-zinc-700 mx-2">·</span>
                <span className="text-zinc-500">{titles}</span>
              </>
            )}
          </p>
        </div>
        <div className="flex gap-2 shrink-0">
          <Button
            variant="ghost"
            size="sm"
            onClick={onClear}
            className="h-8 px-3 text-[13px] text-zinc-400 hover:text-zinc-100 border border-zinc-800"
          >
            Clear
          </Button>
          <Button
            size="sm"
            onClick={onPlay}
            className="h-8 px-4 text-[13px] bg-zinc-100 text-black hover:bg-white"
          >
            Play ›
          </Button>
        </div>
      </div>
    </div>
  );
}
