"use client";

import { ArrowUpRight } from "lucide-react";

function ImdbBadge() {
  return (
    <svg width="28" height="14" viewBox="0 0 36 18" fill="none" aria-hidden="true">
      <rect width="36" height="18" rx="3" fill="#F5C518" />
      <text
        x="18"
        y="13"
        textAnchor="middle"
        fill="#000000"
        fontSize="10.5"
        fontWeight="900"
        fontFamily="system-ui, -apple-system, sans-serif"
        letterSpacing="-0.4"
      >
        IMDb
      </text>
    </svg>
  );
}

function TmdbBadge() {
  return (
    <svg width="32" height="14" viewBox="0 0 42 18" fill="none" aria-hidden="true">
      <rect width="42" height="18" rx="3" fill="#0D253F" />
      <text
        x="21"
        y="12.5"
        textAnchor="middle"
        fill="#01B4E4"
        fontSize="9.5"
        fontWeight="800"
        fontFamily="system-ui, -apple-system, sans-serif"
        letterSpacing="0.4"
      >
        TMDB
      </text>
    </svg>
  );
}

export function MediaExternalLinks({
  title,
  simklUrl,
  imdbId,
  tmdbId,
}: {
  title: string;
  simklUrl?: string | null;
  imdbId?: string | null;
  tmdbId?: number | string | null;
}) {
  if (!simklUrl && !imdbId && !tmdbId) return null;

  return (
    <footer className="flex items-center gap-2 pt-2">
      {simklUrl && (
        <a
          href={simklUrl}
          target="_blank"
          rel="noreferrer"
          aria-label={`View ${title} on Simkl`}
          title="View on Simkl"
          className="inline-flex h-8 items-center gap-1.5 rounded-full border border-white/[0.09] bg-white/[0.04] px-3 opacity-70 no-underline transition-[background-color,border-color,opacity] duration-150 hover:border-white/20 hover:bg-white/[0.1] hover:opacity-100"
        >
          {/* eslint-disable-next-line @next/next/no-img-element */}
          <img src="/api/providers/simkl/logo" alt="Simkl" width={14} height={14} />
          <ArrowUpRight size={12} className="text-white/55" aria-hidden="true" />
        </a>
      )}
      {imdbId && (
        <a
          href={`https://www.imdb.com/title/${imdbId}/`}
          target="_blank"
          rel="noreferrer"
          aria-label={`View ${title} on IMDb`}
          title="View on IMDb"
          className="inline-flex h-8 items-center gap-1.5 rounded-full border border-white/[0.09] bg-white/[0.04] px-2.5 opacity-70 no-underline transition-[background-color,border-color,opacity] duration-150 hover:border-white/20 hover:bg-white/[0.1] hover:opacity-100"
        >
          <ImdbBadge />
          <ArrowUpRight size={12} className="text-white/55" aria-hidden="true" />
        </a>
      )}
      {tmdbId && (
        <a
          href={`https://www.themoviedb.org/movie/${tmdbId}`}
          target="_blank"
          rel="noreferrer"
          aria-label={`View ${title} on TMDB`}
          title="View on TMDB"
          className="inline-flex h-8 items-center gap-1.5 rounded-full border border-white/[0.09] bg-white/[0.04] px-2.5 opacity-70 no-underline transition-[background-color,border-color,opacity] duration-150 hover:border-white/20 hover:bg-white/[0.1] hover:opacity-100"
        >
          <TmdbBadge />
          <ArrowUpRight size={12} className="text-white/55" aria-hidden="true" />
        </a>
      )}
    </footer>
  );
}
