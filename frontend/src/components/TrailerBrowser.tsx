"use client";

import { useEffect, useState } from "react";
import { useQuery } from "@tanstack/react-query";
import { fetchMovies } from "@/lib/api";
import type { MovieRead } from "@/types/movies";
import { TrailerCard } from "@/components/TrailerCard";

const COLS = 3;

export function TrailerBrowser() {
  const [selectedId, setSelectedId] = useState<number | null>(null);
  const { data: movies = [], isLoading } = useQuery({
    queryKey: ["movies", "added"],
    queryFn: () => fetchMovies("added"),
  });

  // ESC closes
  useEffect(() => {
    const h = (e: KeyboardEvent) => { if (e.key === "Escape") setSelectedId(null); };
    window.addEventListener("keydown", h);
    return () => window.removeEventListener("keydown", h);
  }, []);

  const totalRows = Math.ceil(movies.length / COLS);

  return (
    <div className="min-h-screen bg-[#0a0a0a]">
      {isLoading ? (
        <div className="flex items-center justify-center h-40">
          <p className="text-zinc-700 text-[13px]">Loading…</p>
        </div>
      ) : (
        <div className="relative">
          <div className="grid grid-cols-3 gap-10 p-10 pb-24">
            {movies.map((movie, idx) => {
              const row = Math.floor(idx / COLS);
              const col = idx % COLS;
              return (
                <TrailerCard
                  key={movie.movie_id}
                  movie={movie}
                  isSelected={selectedId === movie.movie_id}
                  isOtherSelected={selectedId !== null && selectedId !== movie.movie_id}
                  rowIndex={row}
                  colIndex={col}
                  totalRows={totalRows}
                  totalCols={COLS}
                  onSelect={() => setSelectedId(prev => prev === movie.movie_id ? null : movie.movie_id)}
                  onClose={() => setSelectedId(null)}
                />
              );
            })}
          </div>
        </div>
      )}
    </div>
  );
}
