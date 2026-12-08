"use client";

import { useCallback, useEffect, useLayoutEffect, useRef, useState } from "react";
import { useQuery, useQueryClient } from "@tanstack/react-query";
import { motion } from "motion/react";
import { Maximize2, Minimize2, X } from "lucide-react";
import { VaultError } from "@/lib/http";
import { getListConnectionsQueryKey, useCreatePlayback } from "@/lib/api/vault";
import { feedback } from "../lib/feedback";
import {
  extractReleaseBadges,
  formatBytes,
  launchInPlayer,
  type PlayerId,
} from "../lib/preferences";
import { mediaEntriesQuery, type Media } from "../lib/queries";
import type { ConnectedAccount } from "./VaultDock";
import { ProviderLogo } from "./BrandLogos";
import { CinemaArtwork } from "./CinemaArtwork";
import { PillScroller } from "./PillScroller";
import { TrailerPlayer } from "./TrailerPlayer";

const EXPAND_SCALE = 1.75;
const MAX_EXPAND_WIDTH = 920;
const QUIET_DELAY_MS = 2_200;
const WAKE_THROTTLE_MS = 250;
const COPY_FEEDBACK_MS = 1_800;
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

/** Shelf-anchored, native compositor-sticky 16:9 trailer stage with auto-hide chrome and fullscreen. */
export function TrailerStage({
  media,
  accounts,
  connectionIds,
  player,
  sound,
  shelfRef,
  cardRefs,
  trailerPositions,
  onClose,
}: {
  media: Media;
  accounts: ConnectedAccount[];
  connectionIds: string[];
  player: PlayerId;
  sound: boolean;
  shelfRef: React.RefObject<HTMLElement | null>;
  cardRefs: React.RefObject<Map<string, HTMLButtonElement | null>>;
  trailerPositions: React.RefObject<Map<string, number>>;
  onClose: () => void;
}) {
  const client = useQueryClient();
  const shellRef = useRef<HTMLDivElement>(null);
  const quietTimer = useRef<number | null>(null);
  const copiedTimer = useRef<number | null>(null);
  const lastWakeRef = useRef(0);
  const [box, setBox] = useState<StageBox | null>(null);
  const [hoveringControls, setHoveringControls] = useState(false);
  const [isFullscreen, setIsFullscreen] = useState(false);
  const [quiet, setQuiet] = useState(false);
  const [copiedEntryId, setCopiedEntryId] = useState<string | null>(null);

  useEffect(() => {
    return () => {
      if (copiedTimer.current !== null) window.clearTimeout(copiedTimer.current);
    };
  }, []);

  const entries = useQuery(mediaEntriesQuery(media.id, connectionIds));
  const play = useCreatePlayback({
    mutation: {
      onSuccess: (result, { data: { entryId } }) => {
        void launchInPlayer(player, result.streamUrl)
          .then((outcome) => {
            if (outcome === "copied") {
              setCopiedEntryId(entryId);
              if (copiedTimer.current !== null) window.clearTimeout(copiedTimer.current);
              copiedTimer.current = window.setTimeout(() => {
                setCopiedEntryId((prev) => (prev === entryId ? null : prev));
              }, COPY_FEEDBACK_MS);
            }
          })
          .catch(() => {
            // Ignore clipboard permission denials; user can retry or switch player.
          });
      },
      onError: (err) => {
        if (err instanceof VaultError && err.status === 409) {
          void client.invalidateQueries({ queryKey: getListConnectionsQueryKey() });
        }
      },
    },
  });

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
      if (target instanceof HTMLElement && target.closest(EDITABLE_FIELD_SELECTOR)) return;
      if (
        (event.key === "f" || event.key === "F") &&
        !event.metaKey &&
        !event.ctrlKey &&
        !event.altKey
      ) {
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
    const cardEl = cardRefs.current.get(media.id);
    if (!shelfEl || !cardEl) return;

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
    window.addEventListener("resize", measure);
    return () => {
      observer.disconnect();
      window.removeEventListener("resize", measure);
    };
  }, [media.id, shelfRef, cardRefs]);

  const list = entries.data ?? [];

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
        <motion.div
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
            className="cinema-stage-shell"
            data-quiet={isQuiet || undefined}
            onPointerMove={wakeChrome}
            onPointerEnter={wakeChrome}
            onDoubleClick={(e) => {
              if (e.target instanceof HTMLElement && e.target.closest(INTERACTIVE_CONTROL_SELECTOR))
                return;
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
              {entries.error && (
                <button type="button" className="sym-pill" onClick={() => void entries.refetch()}>
                  Retry
                </button>
              )}
              {play.error && (
                <p className="vault-gate-error" role="alert">
                  {play.error instanceof Error ? play.error.message : "Could not start playback."}
                </p>
              )}
              {list.length > 0 && (
                <PillScroller label="Available copies" itemCount={list.length} className="w-full">
                  {list.map((entry, index) => {
                    const size = entry.sizeBytes > 0 ? formatBytes(entry.sizeBytes) : null;
                    const badges = extractReleaseBadges(entry.name);
                    const opening = play.isPending && play.variables?.data.entryId === entry.id;
                    const copied = copiedEntryId === entry.id;
                    const account = accounts.find((a) => a.id === entry.connectionId);
                    const accountLabel = account ? account.accountName : undefined;
                    const tooltip = accountLabel ? `${entry.name} · ${accountLabel}` : entry.name;
                    return (
                      <button
                        key={entry.id}
                        type="button"
                        className="sym-pill"
                        title={tooltip}
                        aria-label={`Play ${tooltip}`}
                        disabled={play.isPending}
                        onClick={() => {
                          feedback(sound, "play");
                          play.mutate({ data: { entryId: entry.id } });
                        }}
                      >
                        {account && (
                          <ProviderLogo
                            logoUrl={account.logoUrl}
                            label={account.providerLabel}
                            size={13}
                          />
                        )}
                        {opening ? (
                          <span>…</span>
                        ) : copied ? (
                          <span>Copied</span>
                        ) : (
                          <>
                            {entry.videoResolution && <span>{entry.videoResolution}</span>}
                            {badges.map((badge) => (
                              <span key={badge} className="text-white/75">
                                {badge}
                              </span>
                            ))}
                            {size && <span className="text-white/55">{size}</span>}
                            {!entry.videoResolution && badges.length === 0 && !size && (
                              <span>{index + 1}</span>
                            )}
                          </>
                        )}
                      </button>
                    );
                  })}
                </PillScroller>
              )}
            </div>
          </div>
        </motion.div>
      </div>
    </div>
  );
}
