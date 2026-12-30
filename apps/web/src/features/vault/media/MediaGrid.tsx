"use client";

import { useEffect, useEffectEvent, useRef, useState } from "react";
import dynamic from "next/dynamic";
import { RefreshCw } from "lucide-react";
import { AnimatePresence, m } from "motion/react";
import { feedback } from "../lib/feedback";
import type { MoviePresentation } from "../lib/queries";
import { TitleCard } from "./TitleCard";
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

const EAGER_CARD_COUNT = 9;
const HIGH_PRIORITY_CARD_COUNT = 3;
const LOAD_MORE_ROOT_MARGIN = "1400px";
const SKELETON_COUNT = 9;
const NEXT_PAGE_SKELETON_COUNT = 3;
const EDITABLE_FIELD_SELECTOR = "input, textarea, select, [contenteditable]";
const PREVIEW_INTERACTIVE_SELECTOR =
  ".cinema-stage-wrap, .cinema-card, .vault-select-popup, .vault-dock, .vault-sheet-popup, .vault-toast";

function gridColumnCount(container: HTMLElement | null): number {
  if (!container) return 1;
  const cols = getComputedStyle(container).gridTemplateColumns.trim();
  return cols ? cols.split(/\s+/).length : 1;
}

/**
 * Shared 16:9 media shelf: owns card refs, infinite-scroll observer, keyboard/outside-click preview
 * controls (via React 19 `useEffectEvent`), and the morphing `TrailerStage`.
 */
export function MediaGrid({
  items,
  filterKey = "",
  isPending,
  hasNextPage,
  isFetchingNextPage,
  isFetchNextPageError,
  onLoadMore,
  sound,
  defaultHasPlayableEntries = false,
  renderStageFooter,
}: {
  items: MoviePresentation[];
  filterKey?: string;
  isPending: boolean;
  hasNextPage: boolean;
  isFetchingNextPage: boolean;
  isFetchNextPageError: boolean;
  onLoadMore: () => void;
  sound: boolean;
  defaultHasPlayableEntries?: boolean;
  renderStageFooter?: (media: MoviePresentation) => React.ReactNode;
}) {
  const [openState, setOpenState] = useState<{
    id: string;
    filterKey: string;
    initialBox: StageBox | null;
  } | null>(null);
  const shelfRef = useRef<HTMLElement>(null);
  const cardRefs = useRef(new Map<string, HTMLButtonElement | null>());
  const trailerPositions = useRef(new Map<string, number>());
  const loadMoreSentinel = useRef<HTMLDivElement>(null);

  const openMediaId = openState?.filterKey === filterKey ? openState.id : null;
  const openInitialBox = openState?.filterKey === filterKey ? openState.initialBox : null;
  const activeMedia = openMediaId ? (items.find((m) => m.id === openMediaId) ?? null) : null;

  function openMedia(nextId: string) {
    const initialBox = measureStageBox(cardRefs.current.get(nextId), shelfRef.current);
    feedback(sound, "open");
    setOpenState({ id: nextId, filterKey, initialBox });
  }

  function closePreview() {
    if (!openMediaId) return;
    feedback(sound, "close");
    cardRefs.current.get(openMediaId)?.focus({ preventScroll: true });
    setOpenState(null);
  }

  const handleLoadMore = useEffectEvent(() => {
    if (!isFetchingNextPage && !isFetchNextPageError) {
      onLoadMore();
    }
  });

  useEffect(() => {
    const target = loadMoreSentinel.current;
    if (!target || !hasNextPage) return;
    const observer = new IntersectionObserver(
      (entries) => {
        if (entries[0]?.isIntersecting) {
          handleLoadMore();
        }
      },
      { rootMargin: LOAD_MORE_ROOT_MARGIN },
    );
    observer.observe(target);
    return () => observer.disconnect();
  }, [hasNextPage]);

  const handleKeyDown = useEffectEvent((event: KeyboardEvent) => {
    if (event.metaKey || event.ctrlKey || event.altKey) return;
    const target = event.target;
    const inField =
      target instanceof HTMLElement && Boolean(target.closest(EDITABLE_FIELD_SELECTOR));

    if (event.key === "Escape" && openMediaId) {
      event.preventDefault();
      closePreview();
      return;
    }

    if (inField || !openMediaId || items.length === 0) return;

    const currentIndex = items.findIndex((m) => m.id === openMediaId);
    if (currentIndex < 0) return;

    let step = 0;
    if (event.key === "ArrowRight") step = 1;
    else if (event.key === "ArrowLeft") step = -1;
    else if (event.key === "ArrowDown") step = gridColumnCount(shelfRef.current);
    else if (event.key === "ArrowUp") step = -gridColumnCount(shelfRef.current);
    if (step === 0) return;

    const nextIndex = Math.max(0, Math.min(items.length - 1, currentIndex + step));
    if (nextIndex === currentIndex) return;
    event.preventDefault();
    const nextMedia = items[nextIndex];
    if (!nextMedia) return;
    openMedia(nextMedia.id);
    cardRefs.current.get(nextMedia.id)?.scrollIntoView({ behavior: "smooth", block: "nearest" });
  });

  useEffect(() => {
    window.addEventListener("keydown", handleKeyDown);
    return () => window.removeEventListener("keydown", handleKeyDown);
  }, []);

  const handlePointerDown = useEffectEvent((event: PointerEvent) => {
    if (event.button !== 0 || !openMediaId) return;
    const target = event.target;
    if (!(target instanceof Element)) return;
    if (target.closest(PREVIEW_INTERACTIVE_SELECTOR)) return;
    closePreview();
  });

  useEffect(() => {
    if (!openMediaId) return;
    document.addEventListener("pointerdown", handlePointerDown, { passive: true });
    return () => document.removeEventListener("pointerdown", handlePointerDown);
  }, [openMediaId]);

  function registerCardRef(id: string, el: HTMLButtonElement | null) {
    if (el) {
      cardRefs.current.set(id, el);
    } else {
      cardRefs.current.delete(id);
    }
  }

  return (
    <>
      <main
        ref={shelfRef}
        className="cinema-shelf"
        data-has-open={activeMedia ? "true" : undefined}
        aria-label="Titles"
      >
        {isPending && items.length === 0 ? (
          Array.from({ length: SKELETON_COUNT }, (_, i) => (
            <div key={i} className="vault-skeleton-card" aria-hidden="true" />
          ))
        ) : (
          <AnimatePresence initial={false}>
            {items.map((media, index) => (
              <m.div
                key={media.id}
                initial={false}
                exit={{ opacity: 0, scale: 0.96 }}
                transition={{ duration: 0.2, ease: [0.22, 1, 0.36, 1] }}
                className="min-w-0"
              >
                <TitleCard
                  item={{
                    id: media.id,
                    title: media.title,
                    backdropUrl: media.backdropUrl,
                    logoUrl: media.logoUrl,
                  }}
                  isOpen={openMediaId === media.id}
                  onIntent={preloadTrailerStage}
                  eager={index < EAGER_CARD_COUNT}
                  priority={index < HIGH_PRIORITY_CARD_COUNT ? "high" : undefined}
                  registerRef={registerCardRef}
                  onClick={() => {
                    if (openMediaId === media.id) {
                      closePreview();
                    } else {
                      openMedia(media.id);
                    }
                  }}
                />
              </m.div>
            ))}
          </AnimatePresence>
        )}

        {isFetchingNextPage &&
          Array.from({ length: NEXT_PAGE_SKELETON_COUNT }, (_, i) => (
            <div key={`next-${i}`} className="vault-skeleton-card" aria-hidden="true" />
          ))}

        <div className="cinema-sticky-layer">
          <AnimatePresence>
            {activeMedia && (
              <TrailerStage
                key={activeMedia.id}
                media={activeMedia}
                defaultHasPlayableEntries={defaultHasPlayableEntries}
                footer={renderStageFooter?.(activeMedia)}
                sound={sound}
                shelfRef={shelfRef}
                cardRefs={cardRefs}
                trailerPositions={trailerPositions}
                initialBox={openInitialBox}
                onClose={closePreview}
              />
            )}
          </AnimatePresence>
        </div>
      </main>
      {hasNextPage && <div ref={loadMoreSentinel} className="h-4" aria-hidden="true" />}
      {isFetchingNextPage && (
        <span className="sr-only" role="status">
          Loading more titles…
        </span>
      )}
      {isFetchNextPageError && (
        <div className="vault-shelf-footer">
          <button
            type="button"
            className="sym-pill"
            aria-label="Retry loading more titles"
            title="Retry loading more titles"
            onClick={() => {
              feedback(sound, "open");
              onLoadMore();
            }}
          >
            <RefreshCw size={13} aria-hidden="true" />
          </button>
        </div>
      )}
      {!isPending &&
        !hasNextPage &&
        !isFetchingNextPage &&
        !isFetchNextPageError &&
        items.length > 0 && (
          <div className="vault-shelf-footer" aria-hidden="true">
            <span className="vault-shelf-end-dot" />
          </div>
        )}
    </>
  );
}
