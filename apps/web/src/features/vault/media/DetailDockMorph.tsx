"use client";

import { useEffect, useId, useRef, useState } from "react";
import Link from "next/link";
import { useQueryClient } from "@tanstack/react-query";
import { m } from "motion/react";
import { Bookmark, Eye, Film } from "lucide-react";
import {
  getGetMediaQueryKey,
  getListLibraryMoviesInfiniteQueryKey,
  useUpdateWatchStatus,
} from "@/lib/api/vault";
import type { MediaDetailWatchStatus } from "@/lib/api/vault.schemas";
import { feedback } from "../lib/feedback";

const SPLIT_SPRING = {
  type: "spring" as const,
  stiffness: 340,
  damping: 28,
  mass: 0.9,
};

const PILL_SIZE = 30;
const PILL_GAP = 8;
const TITLE_GAP = 10;

/**
 * Option 2A — True Liquid Split center dock control for `/media/[id]`.
 *
 * At the top of the page, renders Vault's unified `[Film | Bookmark]` navigation capsule.
 * Scrolling past the hero physically stretches a subtle metaball bridge and pinches the
 * capsule apart into two 30px circular Watchlist (`Bookmark`) and Watched (`Eye`) pills
 * gliding right while the movie title softly focuses into place on the left.
 */
export function DetailDockMorph({
  mediaId,
  title,
  status,
  scrolled,
  sound,
  onError,
}: {
  mediaId: string;
  title: string;
  status: MediaDetailWatchStatus;
  scrolled: boolean;
  sound: boolean;
  onError?: (err: unknown) => void;
}) {
  const filterId = useId();
  const client = useQueryClient();
  const titleMeasureRef = useRef<HTMLSpanElement>(null);
  const [titleWidth, setTitleWidth] = useState(0);
  const [optimistic, setOptimistic] = useState<MediaDetailWatchStatus | null>(null);

  const current = optimistic ?? status;
  const inWatchlist = current === "PLAN_TO_WATCH";
  const watched = current === "WATCHED";

  const mutation = useUpdateWatchStatus({
    mutation: {
      onSuccess: async () => {
        await Promise.all([
          client.invalidateQueries({ queryKey: getGetMediaQueryKey(mediaId) }),
          client.invalidateQueries({ queryKey: getListLibraryMoviesInfiniteQueryKey() }),
          client.invalidateQueries({ queryKey: ["watchlist"] }),
        ]);
        setOptimistic(null);
      },
      onError: (err) => {
        setOptimistic(null);
        onError?.(err);
      },
    },
  });

  function toggleStatus(next: MediaDetailWatchStatus) {
    feedback(sound, next === "NONE" ? "close" : "open");
    setOptimistic(next);
    mutation.mutate({ id: mediaId, data: { status: next } });
  }

  useEffect(() => {
    const el = titleMeasureRef.current;
    if (!el) return;
    const observer = new ResizeObserver((entries) => {
      const entry = entries[0];
      if (!entry) return;
      const nextWidth = entry.borderBoxSize?.[0]?.inlineSize ?? entry.contentRect.width;
      setTitleWidth(Math.round(nextWidth));
    });
    observer.observe(el);
    return () => observer.disconnect();
  }, [title]);

  const totalScrolledWidth = titleWidth + TITLE_GAP + PILL_SIZE + PILL_GAP + PILL_SIZE;
  const pill1TargetX = totalScrolledWidth / 2 - PILL_SIZE - PILL_GAP - PILL_SIZE / 2;
  const pill2TargetX = totalScrolledWidth / 2 - PILL_SIZE / 2;
  const titleTargetX = -(totalScrolledWidth / 2 - titleWidth / 2);

  return (
    <div className="relative flex h-[30px] items-center justify-center">
      {/* Scoped SVG metaball filter — applied ONLY to the background shape layer */}
      <svg className="pointer-events-none absolute h-0 w-0" aria-hidden="true">
        <defs>
          <filter id={filterId}>
            <feGaussianBlur in="SourceGraphic" stdDeviation="3.2" result="blur" />
            <feColorMatrix
              in="blur"
              mode="matrix"
              values="1 0 0 0 0  0 1 0 0 0  0 0 1 0 0  0 0 0 24 -11"
              result="goo"
            />
            <feComposite in="SourceGraphic" in2="goo" operator="atop" />
          </filter>
        </defs>
      </svg>

      {/* Hidden intrinsic-width measurer matching the rendered title button */}
      <span
        ref={titleMeasureRef}
        aria-hidden="true"
        className="pointer-events-none invisible absolute max-w-[36vw] truncate text-[13px] font-medium tracking-[-0.01em] sm:max-w-[40vw]"
      >
        {title}
      </span>

      {/* LAYER 1: Filtered liquid pill surface — stretches & pinches into two 30px circles */}
      <div
        aria-hidden="true"
        className="pointer-events-none absolute inset-0 flex items-center justify-center"
        style={{ filter: `url(#${filterId})` }}
      >
        <m.div
          initial={false}
          animate={{
            x: scrolled ? (pill1TargetX + pill2TargetX) / 2 : 0,
            scaleX: scrolled ? 0 : 1,
            opacity: scrolled ? 0 : 1,
          }}
          transition={SPLIT_SPRING}
          className="absolute h-[28px] w-[44px] origin-center rounded-full bg-[#19191d]"
        />
        <m.div
          initial={false}
          animate={{ x: scrolled ? pill1TargetX : -18 }}
          transition={SPLIT_SPRING}
          className="absolute h-[30px] w-[30px] rounded-full bg-[#19191d]"
        />
        <m.div
          initial={false}
          animate={{ x: scrolled ? pill2TargetX : 18 }}
          transition={{ ...SPLIT_SPRING, delay: scrolled ? 0.025 : 0 }}
          className="absolute h-[30px] w-[30px] rounded-full bg-[#19191d]"
        />
      </div>

      {/* LAYER 2: Crisp 1px hairline rims, native Links, and WatchStatus controls (unfiltered) */}
      <div className="relative flex h-[30px] items-center justify-center">
        {/* Resting capsule hairline rim — matches VaultTabs width (74px) for zero dock shift */}
        <m.div
          aria-hidden="true"
          initial={false}
          animate={{
            opacity: scrolled ? 0 : 1,
            scaleX: scrolled ? 1.08 : 1,
          }}
          transition={{ duration: 0.14, ease: [0.22, 1, 0.36, 1] }}
          className="pointer-events-none absolute h-[30px] w-[74px] rounded-full border border-white/[0.11]"
        />

        {/* Movie Title focusing in on the left (click scrolls back to top) */}
        <m.button
          type="button"
          initial={false}
          tabIndex={scrolled ? 0 : -1}
          aria-hidden={!scrolled}
          onClick={() => window.scrollTo({ top: 0, behavior: "smooth" })}
          title="Scroll to top"
          animate={{
            opacity: scrolled ? 1 : 0,
            x: scrolled ? titleTargetX : -8,
            filter: scrolled ? "blur(0px)" : "blur(5px)",
          }}
          transition={{ duration: 0.24, ease: [0.22, 1, 0.36, 1] }}
          className={`absolute max-w-[36vw] cursor-pointer truncate text-[13px] font-medium tracking-[-0.01em] text-white/88 transition-colors duration-150 hover:text-white sm:max-w-[40vw] ${
            !scrolled ? "pointer-events-none" : ""
          }`}
        >
          {title}
        </m.button>

        {/* Pill 1 carriage: Library Link (at top) → Watchlist Bookmark toggle (scrolled) */}
        <m.div
          initial={false}
          animate={{ x: scrolled ? pill1TargetX : -18 }}
          transition={SPLIT_SPRING}
          className="absolute grid h-[30px] w-[30px] place-items-center"
        >
          <Link
            href="/library"
            transitionTypes={["page-fade"]}
            aria-label="Library"
            title="Library"
            tabIndex={scrolled ? -1 : 0}
            aria-hidden={scrolled}
            onClick={() => feedback(sound, "open")}
            className={`col-start-1 row-start-1 grid h-[30px] w-[30px] place-items-center rounded-full text-white/60 no-underline transition-[opacity,transform,color] duration-200 hover:text-white ${
              scrolled ? "pointer-events-none scale-75 opacity-0" : "scale-100 opacity-100"
            }`}
          >
            <Film size={13} aria-hidden="true" />
          </Link>
          <button
            type="button"
            disabled={mutation.isPending}
            tabIndex={scrolled ? 0 : -1}
            aria-hidden={!scrolled}
            aria-pressed={inWatchlist}
            aria-label={inWatchlist ? "Remove from Watchlist" : "Add to Watchlist"}
            title={inWatchlist ? "In Watchlist" : "Add to Watchlist"}
            onClick={() => toggleStatus(inWatchlist ? "NONE" : "PLAN_TO_WATCH")}
            className={`col-start-1 row-start-1 grid h-[30px] w-[30px] cursor-pointer place-items-center rounded-full border border-white/[0.12] text-white/80 transition-[opacity,transform,background-color,color] duration-200 hover:bg-white/[0.08] hover:text-white active:scale-[0.95] disabled:opacity-60 ${
              scrolled ? "scale-100 opacity-100" : "pointer-events-none scale-75 opacity-0"
            }`}
          >
            <Bookmark size={13} fill={inWatchlist ? "currentColor" : "none"} aria-hidden="true" />
          </button>
        </m.div>

        {/* Pill 2 carriage: Watchlist Link (at top) → Watched Eye toggle (scrolled) */}
        <m.div
          initial={false}
          animate={{ x: scrolled ? pill2TargetX : 18 }}
          transition={{ ...SPLIT_SPRING, delay: scrolled ? 0.025 : 0 }}
          className="absolute grid h-[30px] w-[30px] place-items-center"
        >
          <Link
            href="/watchlist"
            transitionTypes={["page-fade"]}
            aria-label="Watchlist"
            title="Watchlist"
            tabIndex={scrolled ? -1 : 0}
            aria-hidden={scrolled}
            onClick={() => feedback(sound, "open")}
            className={`col-start-1 row-start-1 grid h-[30px] w-[30px] place-items-center rounded-full text-white/60 no-underline transition-[opacity,transform,color] duration-200 hover:text-white ${
              scrolled ? "pointer-events-none scale-75 opacity-0" : "scale-100 opacity-100"
            }`}
          >
            <Bookmark size={13} aria-hidden="true" />
          </Link>
          <button
            type="button"
            disabled={mutation.isPending}
            tabIndex={scrolled ? 0 : -1}
            aria-hidden={!scrolled}
            aria-pressed={watched}
            aria-label={watched ? "Mark as unwatched" : "Mark as watched"}
            title={watched ? "Watched" : "Mark as Watched"}
            onClick={() => toggleStatus(watched ? "NONE" : "WATCHED")}
            className={`col-start-1 row-start-1 grid h-[30px] w-[30px] cursor-pointer place-items-center rounded-full border transition-[opacity,transform,background-color,border-color,color] duration-200 hover:bg-white/[0.08] active:scale-[0.95] disabled:opacity-60 ${
              watched
                ? "border-emerald-400/40 text-emerald-300"
                : "border-white/[0.12] text-white/75 hover:text-white"
            } ${scrolled ? "scale-100 opacity-100" : "pointer-events-none scale-75 opacity-0"}`}
          >
            <Eye size={13} aria-hidden="true" />
          </button>
        </m.div>
      </div>
    </div>
  );
}
