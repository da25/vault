"use client";

import { useCallback, useMemo, useState } from "react";
import { useQuery } from "@tanstack/react-query";
import { fetchMovies, getSyncStatus } from "@/lib/api";
import type { MovieRead } from "@/types/movies";
import { Header } from "@/components/Header";
import { MovieGrid } from "@/components/MovieGrid";
import { QueueBar } from "@/components/QueueBar";
import { play } from "@/lib/api";

export function MovieBrowser() {
  const [sortBy, setSortBy] = useState<"added" | "title">("added");
  const [searchQuery, setSearchQuery] = useState("");
  const [queue, setQueue] = useState<number[]>([]);
  const [lastAddedVisPos, setLastAddedVisPos] = useState<number | null>(null);

  const { data: movies = [], isLoading, refetch } = useQuery({
    queryKey: ["movies", sortBy],
    queryFn: () => fetchMovies(sortBy),
  });

  const { data: syncStatus, refetch: refetchStatus } = useQuery({
    queryKey: ["syncStatus"],
    queryFn: getSyncStatus,
    refetchInterval: (query) =>
      query.state.data?.status === "running" ? 2000 : false,
  });

  const filteredMovies = useMemo(() => {
    if (!searchQuery.trim()) return movies;
    const q = searchQuery.toLowerCase();
    return movies.filter(
      (m) =>
        m.title.toLowerCase().includes(q) ||
        m.year.includes(q),
    );
  }, [movies, searchQuery]);

  // Functional setState prevents stale closures (rule: rerender-functional-setstate)
  const handleToggleQueue = useCallback(
    (visPos: number, entryId: number, e: React.MouseEvent) => {
      e.stopPropagation();
      if (e.shiftKey && lastAddedVisPos !== null) {
        const lo = Math.min(lastAddedVisPos, visPos);
        const hi = Math.max(lastAddedVisPos, visPos);
        const range = filteredMovies.slice(lo, hi + 1).map((m) => m.entry_id);
        const allQueued = range.every((id) => queue.includes(id));
        if (allQueued) {
          setQueue((q) => q.filter((id) => !range.includes(id)));
        } else {
          setQueue((q) => [...new Set([...q, ...range])]);
        }
      } else {
        setQueue((q) =>
          q.includes(entryId) ? q.filter((id) => id !== entryId) : [...q, entryId],
        );
      }
      setLastAddedVisPos(visPos);
    },
    [lastAddedVisPos, filteredMovies, queue],
  );

  const handlePlayMovie = useCallback(
    async (movie: MovieRead) => {
      await play({ items: [{ title: movie.title, url: movie.stream_url }] });
    },
    [],
  );

  const handlePlayQueue = useCallback(async () => {
    const queuedMovies = queue
      .map((id) => movies.find((m) => m.entry_id === id))
      .filter((m): m is MovieRead => m !== undefined)
      .sort((a, b) => b.rd_modified_at.localeCompare(a.rd_modified_at));

    await play({ items: queuedMovies.map((m) => ({ title: m.title, url: m.stream_url })) });
    setQueue([]);
  }, [queue, movies]);

  const handleClearQueue = useCallback(() => setQueue([]), []);

  const handleSync = useCallback(async () => {
    const { triggerSync } = await import("@/lib/api");
    await triggerSync();
    refetchStatus();
  }, [refetchStatus]);

  const handleExtract = useCallback(async () => {
    const { triggerExtract } = await import("@/lib/api");
    await triggerExtract();
    refetchStatus();
  }, [refetchStatus]);

  const handleSyncComplete = useCallback(() => {
    refetch();
    refetchStatus();
  }, [refetch, refetchStatus]);

  return (
    <div className="min-h-screen">
      <Header
        count={filteredMovies.length}
        sortBy={sortBy}
        onSortChange={setSortBy}
        searchQuery={searchQuery}
        onSearchChange={setSearchQuery}
        syncStatus={syncStatus ?? null}
        onSync={handleSync}
        onExtract={handleExtract}
        onRefresh={handleSyncComplete}
      />
      <MovieGrid
        movies={filteredMovies}
        queue={queue}
        isLoading={isLoading}
        onToggleQueue={handleToggleQueue}
        onPlayMovie={handlePlayMovie}
        onSync={handleSync}
        onExtract={handleExtract}
      />
      <QueueBar
        queue={queue}
        movies={movies}
        onClear={handleClearQueue}
        onPlay={handlePlayQueue}
      />
    </div>
  );
}
