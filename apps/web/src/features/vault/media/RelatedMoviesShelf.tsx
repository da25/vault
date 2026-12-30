"use client";

import { useCallback, useEffect, useRef, useState } from "react";
import dynamic from "next/dynamic";
import { useQuery, useQueryClient } from "@tanstack/react-query";
import { AnimatePresence } from "motion/react";
import { getGetMediaQueryOptions, resolveMedia } from "@/lib/api/vault";
import type { RecommendedMovie } from "@/lib/api/vault.schemas";
import { feedback } from "../lib/feedback";
import type { Media } from "../lib/queries";
import { TitleCard } from "./TitleCard";
import { WatchStatusToggles } from "./WatchStatusToggles";
import { measureStageBox, type StageBox } from "./stageBox";

const TrailerStage = dynamic(() => import("./TrailerStage").then((mod) => mod.TrailerStage), {
  ssr: false,
});

let trailerStagePreloaded = false;
function preloadTrailerStage(): void {
  if (trailerStagePreloaded || typeof window === "undefined") return;
  trailerStagePreloaded = true;
  void import("./TrailerStage");
  void import("./TrailerPlayer");
}

const INTERACTIVE_OUTSIDE_SELECTOR =
  ".cinema-stage-wrap, .cinema-card, .vault-select-popup, .vault-dock, .vault-sheet-popup, .vault-toast";

/**
 * Recommended / Similar shelf with lazy-resolving in-place `TrailerStage`:
 * opens immediately with the card's artwork, then resolves the Simkl movie on demand
 * to stream its trailer, show real Watchlist/Watched toggles, and link Play straight
 * to `/media/[uuid]` without an extra redirect.
 */
export function RelatedMoviesShelf({
  id,
  heading,
  items,
  sound,
  openCardKey,
  onOpenCardKeyChange,
  onWatchStatusError,
}: {
  id: string;
  heading: string;
  items: RecommendedMovie[];
  sound: boolean;
  openCardKey?: string | null;
  onOpenCardKeyChange?: (next: string | null) => void;
  onWatchStatusError?: (err: unknown) => void;
}) {
  const client = useQueryClient();
  const shelfRef = useRef<HTMLDivElement>(null);
  const cardRefs = useRef(new Map<string, HTMLButtonElement | null>());
  const trailerPositions = useRef(new Map<string, number>());
  const [localOpenKey, setLocalOpenKey] = useState<string | null>(null);
  const [initialBoxState, setInitialBoxState] = useState<{
    cardId: string;
    box: StageBox | null;
  } | null>(null);

  const currentOpenKey = openCardKey !== undefined ? openCardKey : localOpenKey;
  const setOpenKey = onOpenCardKeyChange ?? setLocalOpenKey;
  const shelfPrefix = `${id}:`;
  const openSimklId =
    currentOpenKey && currentOpenKey.startsWith(shelfPrefix)
      ? Number(currentOpenKey.slice(shelfPrefix.length))
      : null;

  const activeItem =
    openSimklId !== null ? (items.find((item) => item.simklId === openSimklId) ?? null) : null;

  const resolvedQuery = useQuery({
    queryKey: ["resolve-related", activeItem?.simklId],
    enabled: activeItem !== null,
    staleTime: Number.POSITIVE_INFINITY,
    gcTime: 10 * 60_000,
    retry: 1,
    queryFn: async ({ signal }) => {
      if (!activeItem) throw new Error("No active item");
      const resolved = await resolveMedia(
        {
          provider: "simkl",
          type: "movie",
          externalId: String(activeItem.simklId),
        },
        { signal },
      );
      return client.fetchQuery(
        getGetMediaQueryOptions(resolved.mediaId, {
          query: { staleTime: 60_000 },
        }),
      );
    },
  });

  const registerCardRef = useCallback((cardId: string, el: HTMLButtonElement | null) => {
    if (el) cardRefs.current.set(cardId, el);
    else cardRefs.current.delete(cardId);
  }, []);

  const closePreview = useCallback(() => {
    if (openSimklId === null) return;
    feedback(sound, "close");
    cardRefs.current.get(`simkl-${openSimklId}`)?.focus({ preventScroll: true });
    setOpenKey(null);
  }, [openSimklId, setOpenKey, sound]);

  useEffect(() => {
    if (openSimklId === null) return;
    function onKeyDown(event: KeyboardEvent) {
      if (event.key === "Escape") {
        event.preventDefault();
        closePreview();
      }
    }
    function onPointerDown(event: PointerEvent) {
      const target = event.target;
      if (!(target instanceof Element)) return;
      if (target.closest(INTERACTIVE_OUTSIDE_SELECTOR)) return;
      closePreview();
    }
    window.addEventListener("keydown", onKeyDown);
    document.addEventListener("pointerdown", onPointerDown, { passive: true });
    return () => {
      window.removeEventListener("keydown", onKeyDown);
      document.removeEventListener("pointerdown", onPointerDown);
    };
  }, [closePreview, openSimklId]);

  if (items.length === 0) return null;

  const resolvedDetail = resolvedQuery.data;
  const stageMedia: Media | null = activeItem
    ? {
        id: resolvedDetail?.id ?? `simkl-${activeItem.simklId}`,
        type: "movie",
        title: resolvedDetail?.title ?? activeItem.title,
        backdropUrl: resolvedDetail?.backdropUrl ?? activeItem.backdropUrl ?? undefined,
        logoUrl: resolvedDetail?.logoUrl ?? activeItem.logoUrl ?? undefined,
        youtubeTrailerKey: resolvedDetail?.youtubeTrailerKey ?? undefined,
        connectionIds: [],
        watchStatus: resolvedDetail?.watchStatus ?? "NONE",
        watched: resolvedDetail?.watched ?? false,
        releasedDate: resolvedDetail?.releasedDate ?? undefined,
        runtimeMinutes: resolvedDetail?.runtimeMinutes ?? undefined,
        genres: resolvedDetail?.genres ?? [],
      }
    : null;

  return (
    <section aria-labelledby={id}>
      <h2 id={id} className="mb-4 text-[15px] font-medium tracking-[-0.015em] text-white/88">
        {heading}
      </h2>

      <div
        ref={shelfRef}
        className="cinema-shelf !p-0"
        data-has-open={openSimklId !== null ? "true" : undefined}
      >
        {items.map((item) => {
          const cardId = `simkl-${item.simklId}`;
          const isOpen = openSimklId === item.simklId;
          return (
            <TitleCard
              key={item.simklId}
              item={{
                id: cardId,
                title: item.title,
                backdropUrl: item.backdropUrl,
                logoUrl: item.logoUrl,
              }}
              isOpen={isOpen}
              onIntent={preloadTrailerStage}
              registerRef={registerCardRef}
              onClick={() => {
                if (isOpen) {
                  closePreview();
                } else {
                  feedback(sound, "open");
                  setInitialBoxState({
                    cardId,
                    box: measureStageBox(cardRefs.current.get(cardId), shelfRef.current),
                  });
                  setOpenKey(`${shelfPrefix}${item.simklId}`);
                }
              }}
            />
          );
        })}

        <div className="cinema-sticky-layer">
          <AnimatePresence>
            {activeItem && stageMedia && (
              <TrailerStage
                key={`simkl-${activeItem.simklId}`}
                media={stageMedia}
                anchorId={`simkl-${activeItem.simklId}`}
                detailHref={
                  resolvedDetail
                    ? `/media/${resolvedDetail.id}`
                    : `/media/simkl/movie/${activeItem.simklId}`
                }
                canPrefetch={Boolean(resolvedDetail)}
                sound={sound}
                shelfRef={shelfRef}
                cardRefs={cardRefs}
                trailerPositions={trailerPositions}
                initialBox={
                  initialBoxState?.cardId === `simkl-${activeItem.simklId}`
                    ? initialBoxState.box
                    : null
                }
                onClose={closePreview}
                footer={
                  resolvedDetail ? (
                    <WatchStatusToggles
                      mediaId={resolvedDetail.id}
                      status={resolvedDetail.watchStatus}
                      sound={sound}
                      variant="stage"
                      onError={onWatchStatusError}
                    />
                  ) : undefined
                }
              />
            )}
          </AnimatePresence>
        </div>
      </div>
    </section>
  );
}
