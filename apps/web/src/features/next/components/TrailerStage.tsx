"use client";

import { useCallback, useEffect, useLayoutEffect, useRef, useState } from "react";
import { motion } from "motion/react";
import { Maximize2, Minimize2, Play, X } from "lucide-react";
import { feedback } from "../lib/feedback";
import type { Media } from "../lib/queries";
import { TrailerPlayer } from "./TrailerPlayer";
import { CinemaArtwork } from "./CinemaArtwork";
import { PillScroller } from "./PillScroller";
import { formatGb, type MockVersion } from "../data/mockCatalog";

const EXPAND_SCALE = 1.75;
const MAX_EXPAND_WIDTH = 920;
const QUIET_DELAY_MS = 2200;
const WAKE_THROTTLE_MS = 250;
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
    Math.abs(a.width - b.width) < 0.5 &&
    Math.abs(a.left - b.left) < 0.5 &&
    Math.abs(a.top - b.top) < 0.5 &&
    Math.abs(a.scale - b.scale) < 0.002 &&
    a.originX === b.originX &&
    a.originY === b.originY
  );
}

/** Shelf-anchored, compositor-sticky 16:9 trailer stage with auto-hide chrome and native fullscreen. */
export function TrailerStage({
  media,
  versions,
  sound,
  shelfRef,
  cardRefs,
  trailerPositions,
  onLaunch,
  onClose,
}: {
  media: Media;
  versions: MockVersion[];
  sound: boolean;
  shelfRef: React.RefObject<HTMLElement | null>;
  cardRefs: React.RefObject<Map<string, HTMLButtonElement | null>>;
  trailerPositions: React.RefObject<Map<string, number>>;
  onLaunch: (media: Media, version: MockVersion, fileName?: string) => void;
  onClose: () => void;
}) {
  const shellRef = useRef<HTMLDivElement>(null);
  const quietTimer = useRef<number | null>(null);
  const lastWakeRef = useRef(0);
  const [box, setBox] = useState<StageBox | null>(null);
  const [multiFiles, setMultiFiles] = useState<MockVersion | null>(null);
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

  useEffect(() => {
    function onFullscreenChange() {
      setIsFullscreen(document.fullscreenElement === shellRef.current);
    }
    function onKeyDown(event: KeyboardEvent) {
      const target = event.target;
      if (target instanceof HTMLElement && target.closest("input, textarea, select, [contenteditable]")) return;
      if ((event.key === "f" || event.key === "F") && !event.metaKey && !event.ctrlKey && !event.altKey) {
        event.preventDefault();
        toggleFullscreen();
      }
    }
    document.addEventListener("fullscreenchange", onFullscreenChange);
    window.addEventListener("keydown", onKeyDown);
    return () => {
      document.removeEventListener("fullscreenchange", onFullscreenChange);
      window.removeEventListener("keydown", onKeyDown);
    };
  }, [toggleFullscreen]);

  const isQuiet = quiet && !multiFiles && !hoveringControls;

  const scheduleQuiet = useCallback(() => {
    if (quietTimer.current !== null) window.clearTimeout(quietTimer.current);
    if (multiFiles || hoveringControls) return;
    quietTimer.current = window.setTimeout(() => setQuiet(true), QUIET_DELAY_MS);
  }, [multiFiles, hoveringControls]);

  const wakeChrome = useCallback(() => {
    const now = performance.now();
    if (!quiet && now - lastWakeRef.current < WAKE_THROTTLE_MS) return;
    lastWakeRef.current = now;
    setQuiet((prev) => (prev ? false : prev));
    scheduleQuiet();
  }, [quiet, scheduleQuiet]);

  useEffect(() => {
    scheduleQuiet();
    return () => {
      if (quietTimer.current !== null) window.clearTimeout(quietTimer.current);
    };
  }, [scheduleQuiet]);

  useLayoutEffect(() => {
    const shelfEl = shelfRef.current;
    const cardEl = cardRefs.current.get(media.id);
    if (!shelfEl || !cardEl) return;

    const gutter = 16;
    const topEdge = 60;

    function measure() {
      const shelf = shelfRef.current;
      const anchor = cardRefs.current.get(media.id);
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
          ((window.innerHeight - topEdge - gutter) * 16) / 9,
        ),
      );
      const height = (width * 9) / 16;
      const leftInShelf = Math.max(minLeft, Math.min(cardLeftInShelf + (card.width - width) / 2, maxRight - width));

      const minTop = padT;
      const maxBottom = shelfRect.height - padB;
      const maxTop =
        maxBottom - minTop >= height
          ? maxBottom - height
          : Math.max(minTop, cardTopInShelf + (card.height - height) / 2);
      const topInShelf = Math.max(minTop, Math.min(cardTopInShelf + (card.height - height) / 2, maxTop));

      const relLeft = leftInShelf - cardLeftInShelf;
      const relTop = topInShelf - cardTopInShelf;
      const scale = card.width / width;
      const denom = 1 - scale;
      const next: StageBox = {
        width,
        left: leftInShelf,
        top: topInShelf,
        scale,
        originX: denom > 0.001 ? `${Math.max(0, Math.min(100, (-relLeft / denom / width) * 100))}%` : "50%",
        originY: denom > 0.001 ? `${Math.max(0, Math.min(100, (-relTop / denom / height) * 100))}%` : "50%",
      };
      setBox((prev) => (sameBox(prev, next) ? prev : next));
    }

    measure();
    const observer = new ResizeObserver(measure);
    observer.observe(shelfEl);
    observer.observe(cardEl);
    window.addEventListener("resize", measure);
    return () => {
      observer.disconnect();
      window.removeEventListener("resize", measure);
    };
  }, [media.id, shelfRef, cardRefs]);

  function triggerPlay(version: MockVersion) {
    feedback(sound, "play");
    if (version.multiFile && version.multiFile.length > 1) {
      setMultiFiles(version);
      return;
    }
    setMultiFiles(null);
    onLaunch(media, version);
  }

  return (
    <div className="cinema-sticky-track">
      <div
        className="cinema-stage-sticky"
        style={{
          width: box ? `${box.width}px` : "100%",
          marginLeft: box ? `${box.left}px` : 0,
          marginTop: box ? `${box.top}px` : 0,
        }}
      >
        <motion.div
          className="cinema-stage-wrap"
          style={{
            transformOrigin: box ? `${box.originX} ${box.originY}` : "center center",
          }}
          initial={{ opacity: 0.72, scale: box ? box.scale : 0.68 }}
          animate={{ opacity: 1, scale: 1 }}
          exit={{ opacity: 0, scale: box ? box.scale : 0.68, pointerEvents: "none" }}
          transition={MORPH_SPRING}
        >
          <div className="cinema-ambilight" aria-hidden="true">
            <CinemaArtwork media={media} decorative />
          </div>
          <div
            ref={shellRef}
            className="cinema-stage-shell"
            data-quiet={isQuiet || undefined}
            onPointerMove={wakeChrome}
            onPointerEnter={wakeChrome}
            onDoubleClick={(e) => {
              if (e.target instanceof HTMLElement && e.target.closest("button, a")) return;
              toggleFullscreen();
            }}
          >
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

            <div
              className="cinema-top-actions cinema-stage-chrome"
              onPointerEnter={() => setHoveringControls(true)}
              onPointerLeave={() => setHoveringControls(false)}
            >
              <button
                type="button"
                className="cinema-close-btn"
                aria-label={isFullscreen ? "Exit fullscreen" : "Fullscreen trailer"}
                title={isFullscreen ? "Exit fullscreen (F)" : "Fullscreen (F or double-click)"}
                onClick={toggleFullscreen}
              >
                {isFullscreen ? <Minimize2 size={15} /> : <Maximize2 size={15} />}
              </button>
              <button
                type="button"
                className="cinema-close-btn"
                aria-label={`Close ${media.title}`}
                onClick={() => {
                  if (document.fullscreenElement === shellRef.current) {
                    void document.exitFullscreen().catch(() => {});
                  }
                  onClose();
                }}
              >
                <X size={16} />
              </button>
            </div>

            <div
              className="cinema-bottom-bar cinema-stage-chrome"
              onPointerEnter={() => setHoveringControls(true)}
              onPointerLeave={() => setHoveringControls(false)}
            >
              {multiFiles?.multiFile ? (
                <PillScroller label="Video files" itemCount={multiFiles.multiFile.length + 1} className="w-full">
                  {multiFiles.multiFile.map((file) => (
                    <button
                      key={file.id}
                      type="button"
                      className="sym-pill"
                      onClick={() => {
                        feedback(sound, "play");
                        onLaunch(media, multiFiles, file.name);
                        setMultiFiles(null);
                      }}
                    >
                      <Play size={11} fill="currentColor" aria-hidden="true" />
                      <span className="max-w-[260px] truncate">{file.name}</span>
                      <span className="text-white/55">{formatGb(file.sizeGb)}</span>
                    </button>
                  ))}
                  <button
                    type="button"
                    className="sym-pill !px-2.5"
                    aria-label="Back"
                    onClick={() => {
                      feedback(sound, "close");
                      setMultiFiles(null);
                    }}
                  >
                    <X size={12} />
                  </button>
                </PillScroller>
              ) : (
                <PillScroller label="Available copies" itemCount={versions.length} className="w-full">
                  {versions.map((v) => (
                    <button
                      key={v.id}
                      type="button"
                      title={v.folderName}
                      className="sym-pill"
                      onClick={() => triggerPlay(v)}
                    >
                      <Play size={11} fill="currentColor" aria-hidden="true" />
                      <span>{v.resolution}</span>
                      <span className="text-white/55">{formatGb(v.sizeGb)}</span>
                    </button>
                  ))}
                </PillScroller>
              )}
            </div>
          </div>
        </motion.div>
      </div>
    </div>
  );
}
