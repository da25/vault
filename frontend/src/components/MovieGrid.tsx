"use client";

import { Button } from "@/components/ui/button";
import { Skeleton } from "@/components/ui/skeleton";
import { MovieCard } from "@/components/MovieCard";
import type { MovieRead } from "@/types/movies";

interface MovieGridProps {
  movies: MovieRead[];
  queue: number[];
  isLoading: boolean;
  onToggleQueue: (visPos: number, entryId: number, e: React.MouseEvent) => void;
  onPlayMovie: (movie: MovieRead) => void;
  onSync: () => void;
  onExtract: () => void;
}

export function MovieGrid({
  movies,
  queue,
  isLoading,
  onToggleQueue,
  onPlayMovie,
  onSync,
  onExtract,
}: MovieGridProps) {
  if (isLoading) {
    return (
      <div className="grid grid-cols-2 sm:grid-cols-3 md:grid-cols-4 lg:grid-cols-6 gap-4 p-6">
        {Array.from({ length: 18 }).map((_, i) => (
          <Skeleton key={i} className="aspect-[2/3] rounded-md bg-zinc-800" />
        ))}
      </div>
    );
  }

  if (movies.length === 0) {
    return <EmptyState onSync={onSync} onExtract={onExtract} />;
  }

  return (
    <div className="grid grid-cols-2 sm:grid-cols-3 md:grid-cols-4 lg:grid-cols-6 gap-4 p-6 pb-24">
      {movies.map((movie, visPos) => (
        <MovieCard
          key={movie.entry_id}
          movie={movie}
          isQueued={queue.includes(movie.entry_id)}
          visPos={visPos}
          onToggleQueue={onToggleQueue}
          onPlay={onPlayMovie}
        />
      ))}
    </div>
  );
}

// Module-level component (rule: rerender-no-inline-components)
function EmptyState({ onSync, onExtract }: { onSync: () => void; onExtract: () => void }) {
  return (
    <div className="flex flex-col items-center justify-center min-h-[60vh] gap-6 px-6 text-center">
      <div className="space-y-2">
        <h2 className="text-xl font-medium text-zinc-100">Real Debrid Vault</h2>
        <p className="text-zinc-500 text-sm">No films yet.</p>
      </div>

      <div className="flex gap-3">
        <Button
          variant="outline"
          className="border-zinc-700 text-zinc-300 hover:bg-zinc-800"
          onClick={onSync}
        >
          Sync
        </Button>
        <Button
          variant="outline"
          className="border-zinc-700 text-zinc-300 hover:bg-zinc-800"
          onClick={onExtract}
        >
          Extract
        </Button>
      </div>

      <p className="text-zinc-600 text-xs max-w-sm leading-relaxed">
        <strong className="text-zinc-500">Sync</strong> mirrors your Real-Debrid account into the
        local database (fast, no TMDB).{" "}
        <strong className="text-zinc-500">Extract</strong> fetches TMDB posters and titles for new
        entries.
      </p>
    </div>
  );
}
