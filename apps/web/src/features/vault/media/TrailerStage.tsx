"use client";

import { startTransition, useCallback, useEffect, useLayoutEffect, useRef, useState } from "react";
import dynamic from "next/dynamic";
import Link from "next/link";
import { useRouter } from "next/navigation";
import { useQuery, useQueryClient } from "@tanstack/react-query";
import { m } from "motion/react";
import { Maximize2, Minimize2, TvMinimal, X } from "lucide-react";
import { getGetMediaEnrichmentQueryOptions, getGetMediaQueryOptions } from "@/lib/api/vault";
import { feedback } from "../lib/feedback";
import type { Media } from "../lib/queries";
import { setTrailerHandoff } from "../lib/trailerHandoff";
import { VaultViewTransition } from "../ui/VaultViewTransition";
import { CinemaArtwork } from "./CinemaArtwork";
import { MediaControlButton } from "./MediaControlButton";

const TrailerPlayer = dynamic(() => import("./TrailerPlayer").then((m) => m.TrailerPlayer), {
  ssr: false,
});

const EXPAND_SCALE = 1.75;
const MAX_EXPAND_WIDTH = 920;
const QUIET_DELAY_MS = 2_200;
const WAKE_THROTTLE_MS = 250;
const BOX_POSITION_EPSILON_PX = 0.5;
const BOX_SCALE_EPSILON = 0.002;
const STAGE_GUTTER_PX = 16;
const STAGE_TOP_EDGE_PX = 60;
const MIN_ORIGIN_SCALE_DELTA = 0.001;
const FALLBACK_COLLAPSED_SCALE = 0.68;
const EDITABLE_FIELD_SELECTOR = "input, textarea, select, [contenteditable]";
const INTERACTIVE_CONTROL_SELECTOR = "button, a, media-mute-button";
export const MORPH_SPRING = { type: "spring" as const, stiffness: 360, damping: 32, mass: 0.82 };

interface StageBox {
  width: number;
  left: number;
  top: number;
  scale: number;
  originX: string;
  originY: string;
}

function sameBox(a: StageBox | null, b: StageBox): boolean {
  return (
    a !== null &&
    Math.abs(a.width - b.width) < BOX_POSITION_EPSILON_PX &&
    Math.abs(a.left - b.left) < BOX_POSITION_EPSILON_PX &&
    Math.abs(a.top - b.top) < BOX_POSITION_EPSILON_PX &&
    Math.abs(a.scale - b.scale) < BOX_SCALE_EPSILON &&
    a.originX === b.originX &&
    a.originY === b.originY
  );
}

/** SF-Symbols-style filled 16:9 widescreen cinema display + stand for playable titles. */
function CinemaScreenSolidIcon({ size = 20 }: { size?: number }) {
  return (
    <svg width={size} height={size} viewBox="0 0 24 24" fill="currentColor" aria-hidden="true">
      <rect x="2" y="3.5" width="20" height="14" rx="2.8" />
      <rect x="7" y="19.5" width="10" height="2" rx="1" />
    </svg>
  );
}

/** Domain-agnostic, shelf-anchored 16:9 trailer stage with auto-hide chrome, fullscreen, and a `footer` slot. */
export function TrailerStage({
  media,
  anchorId,
  detailHref,
  canPrefetch = true,
  defaultHasPlayableEntries = false,
  footer,
  sound,
  shelfRef,
  cardRefs,
  trailerPositions,
  onClose,
}: {
  media: Media;
  anchorId?: string;
  detailHref?: string;
  canPrefetch?: boolean;
  defaultHasPlayableEntries?: boolean;
  footer?: React.ReactNode;
  sound: boolean;
  shelfRef: React.RefObject<HTMLElement | null>;
  cardRefs: React.RefObject<Map<string, HTMLButtonElement | null>>;
  trailerPositions: React.RefObject<Map<string, number>>;
  onClose: () => void;
}) {
  const targetHref = detailHref ?? `/media/${media.id}`;
  const cardAnchorId = anchorId ?? media.id;
  const router = useRouter();
  const queryClient = useQueryClient();
  const shellRef = useRef<HTMLDivElement>(null);
  const quietTimer = useRef<number | null>(null);
  const lastWakeRef = useRef(0);
  const [box, setBox] = useState<StageBox | null>(null);
  const [hoveringControls, setHoveringControls] = useState(false);
  const [isFullscreen, setIsFullscreen] = useState(false);
  const [quiet, setQuiet] = useState(false);

  const toggleFullscreen = useCallback(() => {
    const shell = shellRef.current;
    if (!shell) return;
    if (document.fullscreenElement === shell) {
      feedback(sound, "close");
      void document.exitFullscreen().catch(() => {});
    } else if (shell.requestFullscreen) {
      feedback(sound, "open");
      void shell.requestFullscreen().catch(() => {});
    }
  }, [sound]);

  const captureTrailerHandoff = useCallback(() => {
    if (!media.youtubeTrailerKey) return;
    const videoEl = shellRef.current?.querySelector<HTMLMediaElement>("youtube-video");
    const liveTime = videoEl?.currentTime;
    const trackedTime = trailerPositions.current.get(media.youtubeTrailerKey) ?? 0;
    const currentTime =
      typeof liveTime === "number" && Number.isFinite(liveTime) && liveTime > 0
        ? liveTime
        : trackedTime;
    setTrailerHandoff({
      mediaId: media.id,
      videoId: media.youtubeTrailerKey,
      currentTime,
    });
  }, [media.id, media.youtubeTrailerKey, trailerPositions]);

  useEffect(() => {
    shellRef.current?.focus({ preventScroll: true });
  }, []);

  const mediaDetailQuery = useQuery({
    ...getGetMediaQueryOptions(media.id, { query: { staleTime: 60_000 } }),
    enabled: canPrefetch,
  });
  const hasPlayableEntries = mediaDetailQuery.data
    ? mediaDetailQuery.data.entries.length > 0
    : defaultHasPlayableEntries;

  useEffect(() => {
    if (!canPrefetch) return;
    void queryClient.prefetchQuery(
      getGetMediaEnrichmentQueryOptions(media.id, { query: { staleTime: 5 * 60_000 } }),
    );
  }, [canPrefetch, media.id, queryClient]);

  useEffect(() => {
    function onFullscreenChange() {
      setIsFullscreen(document.fullscreenElement === shellRef.current);
    }
    function onKeyDown(event: KeyboardEvent) {
      const target = event.target;
      if (target instanceof HTMLElement && target.closest(EDITABLE_FIELD_SELECTOR)) return;
      if (
        (event.key === "f" || event.key === "F") &&
        !event.metaKey &&
        !event.ctrlKey &&
        !event.altKey
      ) {
        event.preventDefault();
        toggleFullscreen();
      } else if (
        (event.key === "m" || event.key === "M") &&
        !event.metaKey &&
        !event.ctrlKey &&
        !event.altKey
      ) {
        const muteBtn = shellRef.current?.querySelector<HTMLElement>("media-mute-button");
        if (muteBtn) {
          event.preventDefault();
          muteBtn.click();
        }
      } else if (
        event.key === "Enter" &&
        !event.metaKey &&
        !event.ctrlKey &&
        !event.altKey &&
        !(target instanceof HTMLElement && target.closest(INTERACTIVE_CONTROL_SELECTOR))
      ) {
        event.preventDefault();
        if (document.fullscreenElement === shellRef.current) {
          void document.exitFullscreen().catch(() => {});
        }
        feedback(sound, "open");
        captureTrailerHandoff();
        startTransition(() => {
          router.push(targetHref);
        });
      }
    }
    document.addEventListener("fullscreenchange", onFullscreenChange);
    window.addEventListener("keydown", onKeyDown);
    return () => {
      document.removeEventListener("fullscreenchange", onFullscreenChange);
      window.removeEventListener("keydown", onKeyDown);
    };
  }, [captureTrailerHandoff, router, sound, targetHref, toggleFullscreen]);

  const isQuiet = quiet && !hoveringControls;

  const scheduleQuiet = useCallback(() => {
    if (quietTimer.current !== null) window.clearTimeout(quietTimer.current);
    if (hoveringControls) return;
    quietTimer.current = window.setTimeout(() => setQuiet(true), QUIET_DELAY_MS);
  }, [hoveringControls]);

  function wakeChrome() {
    const now = performance.now();
    if (!quiet && now - lastWakeRef.current < WAKE_THROTTLE_MS) return;
    lastWakeRef.current = now;
    setQuiet((prev) => (prev ? false : prev));
    scheduleQuiet();
  }

  useEffect(() => {
    scheduleQuiet();
    return () => {
      if (quietTimer.current !== null) window.clearTimeout(quietTimer.current);
    };
  }, [scheduleQuiet]);

  useLayoutEffect(() => {
    const shelfEl = shelfRef.current;
    const cardEl = cardRefs.current.get(cardAnchorId);
    if (!shelfEl || !cardEl) return;

    function measure() {
      const shelf = shelfRef.current;
      const anchor = cardRefs.current.get(cardAnchorId);
      if (!shelf || !anchor) return;
      const card = anchor.getBoundingClientRect();
      const shelfRect = shelf.getBoundingClientRect();
      const shelfStyle = getComputedStyle(shelf);
      const padL = parseFloat(shelfStyle.paddingLeft) || 0;
      const padR = parseFloat(shelfStyle.paddingRight) || 0;
      const padT = parseFloat(shelfStyle.paddingTop) || 0;
      const padB = parseFloat(shelfStyle.paddingBottom) || 0;

      const cardLeftInShelf = card.left - shelfRect.left;
      const cardTopInShelf = card.top - shelfRect.top;
      const minLeft = padL;
      const maxRight = shelfRect.width - padR;
      const availableWidth = Math.max(card.width, maxRight - minLeft);

      const width = Math.max(
        card.width,
        Math.min(
          card.width * EXPAND_SCALE,
          MAX_EXPAND_WIDTH,
          availableWidth,
          ((window.innerHeight - STAGE_TOP_EDGE_PX - STAGE_GUTTER_PX) * 16) / 9,
        ),
      );
      const height = (width * 9) / 16;
      const leftInShelf = Math.max(
        minLeft,
        Math.min(cardLeftInShelf + (card.width - width) / 2, maxRight - width),
      );

      const minTop = padT;
      const maxBottom = shelfRect.height - padB;
      const maxTop =
        maxBottom - minTop >= height
          ? maxBottom - height
          : Math.max(minTop, cardTopInShelf + (card.height - height) / 2);
      const topInShelf = Math.max(
        minTop,
        Math.min(cardTopInShelf + (card.height - height) / 2, maxTop),
      );

      const relLeft = leftInShelf - cardLeftInShelf;
      const relTop = topInShelf - cardTopInShelf;
      const scale = card.width / width;
      const denom = 1 - scale;
      const next: StageBox = {
        width,
        left: leftInShelf,
        top: topInShelf,
        scale,
        originX:
          denom > MIN_ORIGIN_SCALE_DELTA
            ? `${Math.max(0, Math.min(100, (-relLeft / denom / width) * 100))}%`
            : "50%",
        originY:
          denom > MIN_ORIGIN_SCALE_DELTA
            ? `${Math.max(0, Math.min(100, (-relTop / denom / height) * 100))}%`
            : "50%",
      };
      setBox((prev) => (sameBox(prev, next) ? prev : next));
    }

    measure();
    const observer = new ResizeObserver(measure);
    observer.observe(shelfEl);
    observer.observe(cardEl);
    window.addEventListener("resize", measure, { passive: true });
    return () => {
      observer.disconnect();
      window.removeEventListener("resize", measure);
    };
  }, [cardAnchorId, shelfRef, cardRefs]);

  return (
    <div className="cinema-sticky-track">
      <div style={{ height: box ? `${box.top}px` : 0 }} aria-hidden="true" />
      <div
        className="cinema-stage-sticky"
        style={{
          width: box ? `${box.width}px` : "100%",
          marginLeft: box ? `${box.left}px` : 0,
        }}
      >
        <m.div
          className="cinema-stage-wrap"
          style={{
            transformOrigin: box ? `${box.originX} ${box.originY}` : "center center",
          }}
          initial={{ opacity: 0.72, scale: box ? box.scale : FALLBACK_COLLAPSED_SCALE }}
          animate={{ opacity: 1, scale: 1 }}
          exit={{
            opacity: 0,
            scale: box ? box.scale : FALLBACK_COLLAPSED_SCALE,
            pointerEvents: "none",
          }}
          transition={MORPH_SPRING}
        >
          <div className="cinema-ambilight" aria-hidden="true">
            <CinemaArtwork media={media} decorative />
          </div>
          <div
            ref={shellRef}
            tabIndex={-1}
            className="cinema-stage-shell outline-none"
            data-quiet={isQuiet || undefined}
            onPointerMove={wakeChrome}
            onPointerLeave={() => {
              if (quietTimer.current !== null) window.clearTimeout(quietTimer.current);
              setHoveringControls(false);
              setQuiet(true);
            }}
            onDoubleClick={(e) => {
              if (e.target instanceof HTMLElement && e.target.closest(INTERACTIVE_CONTROL_SELECTOR))
                return;
              toggleFullscreen();
            }}
          >
            <VaultViewTransition name={isFullscreen ? undefined : "vault-hero"}>
              <div className="cinema-stage-frame">
                <CinemaArtwork media={media} eager />
                {media.youtubeTrailerKey && (
                  <div className="absolute inset-0">
                    <TrailerPlayer
                      positions={trailerPositions}
                      key={media.youtubeTrailerKey}
                      videoId={media.youtubeTrailerKey}
                      title={media.title}
                    />
                  </div>
                )}
              </div>
            </VaultViewTransition>

            <div
              className="cinema-top-actions cinema-stage-chrome"
              onPointerEnter={() => setHoveringControls(true)}
              onPointerLeave={() => setHoveringControls(false)}
            >
              <MediaControlButton
                tier="ghost"
                aria-label={isFullscreen ? "Exit fullscreen" : "Fullscreen trailer"}
                title={isFullscreen ? "Exit fullscreen (F)" : "Fullscreen (F or double-click)"}
                onClick={toggleFullscreen}
              >
                {isFullscreen ? (
                  <Minimize2 size={15} aria-hidden="true" />
                ) : (
                  <Maximize2 size={15} aria-hidden="true" />
                )}
              </MediaControlButton>
              <MediaControlButton
                tier="ghost"
                aria-label={`Close ${media.title}`}
                onClick={() => {
                  if (document.fullscreenElement === shellRef.current) {
                    void document.exitFullscreen().catch(() => {});
                  }
                  onClose();
                }}
              >
                <X size={16} aria-hidden="true" />
              </MediaControlButton>
            </div>

            <div className="cinema-bottom-bar justify-between">
              <Link
                href={targetHref}
                transitionTypes={["nav-forward"]}
                aria-label={`Open ${media.title}`}
                title={`Open ${media.title} (Enter)`}
                onClick={() => {
                  if (document.fullscreenElement === shellRef.current) {
                    void document.exitFullscreen().catch(() => {});
                  }
                  feedback(sound, "open");
                  captureTrailerHandoff();
                }}
                className={`grid h-10 w-10 shrink-0 place-items-center rounded-full border no-underline shadow-[0_6px_22px_rgba(0,0,0,0.45)] transition-[background-color,border-color,color,transform] duration-200 ease-out active:scale-[0.94] ${
                  hasPlayableEntries
                    ? "border-transparent bg-white text-zinc-950 hover:bg-white/90"
                    : "border-white/[0.14] bg-black/45 text-white/80 backdrop-blur-md hover:border-white/30 hover:bg-white/[0.16] hover:text-white"
                }`}
              >
                {hasPlayableEntries ? (
                  <CinemaScreenSolidIcon size={20} />
                ) : (
                  <TvMinimal size={20} strokeWidth={2} aria-hidden="true" />
                )}
              </Link>
              {footer && <div className="flex items-center gap-2">{footer}</div>}
            </div>
          </div>
        </m.div>
      </div>
    </div>
  );
}
