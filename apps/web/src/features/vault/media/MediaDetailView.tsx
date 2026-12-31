"use client";

import { useCallback, useEffect, useRef, useState } from "react";
import { useRouter } from "next/navigation";
import { useQueryClient } from "@tanstack/react-query";
import { AnimatePresence, m } from "motion/react";
import {
  Check,
  ChevronLeft,
  ChevronRight,
  Copy,
  LoaderCircle,
  Maximize2,
  Minimize2,
  Play,
  Volume2,
  VolumeX,
} from "lucide-react";
import { requiresReconnect } from "../lib/useWatchlistRefresh";
import { VaultError, formatErrorDiagnostics } from "@/lib/http";
import {
  getListLibraryMoviesInfiniteQueryKey,
  getListConnectionsQueryKey,
  useCreatePlayback,
  useGetMedia,
  useGetMediaEnrichment,
} from "@/lib/api/vault";
import type { LibraryCopy } from "@/lib/api/vault.schemas";
import { feedback } from "../lib/feedback";
import { PLAYER_OPTIONS, extractReleaseBadges, formatBytes } from "../lib/preferences";
import { absoluteStreamUrl, copyStreamUrl, launchInPlayer } from "../lib/playback";
import { clearTrailerHandoff, peekTrailerHandoff } from "../lib/trailerHandoff";
import { useCopyFeedback } from "../lib/useCopyFeedback";
import { useDismissibleError } from "../lib/useDismissibleError";
import { usePrefersReducedMotion } from "../lib/usePrefersReducedMotion";
import { DockRightControls } from "../shell/DockRightControls";
import { DockBackButton, SearchPill, VaultDock } from "../shell/ShelfControls";
import { useVaultShell } from "../shell/VaultShellContext";
import { ErrorToast } from "../ui/ErrorToast";
import { GateStatus } from "../ui/GateStatus";
import { VaultPageTransition, VaultViewTransition } from "../ui/VaultViewTransition";
import {
  ArtworkImage,
  CAST_AVATAR_ARTWORK,
  CAST_AVATAR_SIZES,
  HERO_BACKDROP_ARTWORK,
  HERO_BACKDROP_SIZES,
  HERO_LOGO_ARTWORK,
  HERO_LOGO_SIZES,
} from "./ArtworkImage";
import { DetailDockMorph } from "./DetailDockMorph";
import { MediaControlButton } from "./MediaControlButton";
import { MediaCopiesSection } from "./MediaCopiesSection";
import {
  DetailCopiesSynopsisSkeleton,
  DetailEnrichmentSkeleton,
  MediaDetailColdSkeleton,
} from "./MediaDetailSkeletons";
import { MediaExternalLinks } from "./MediaExternalLinks";
import { computeSpecColumns } from "./MediaSpecGlyphs";
import { RelatedMoviesShelf } from "./RelatedMoviesShelf";
import { WatchStatusToggles } from "./WatchStatusToggles";
import { findCachedMediaSeed, formatRuntime } from "./mediaDetailHelpers";

const TRAILER_INTRO_SKIP_SECONDS = 5;
const HERO_FANART_DWELL_MS = 1_500;
const DETAIL_STALE_TIME_MS = 60_000;
const ENRICHMENT_STALE_TIME_MS = 30 * 60_000;
const LAUNCH_TOAST_DURATION_MS = 5_000;
const EDITABLE_FIELD_SELECTOR = "input, textarea, select, [contenteditable]";

const HERO_LOGO_STYLE = {
  filter:
    "brightness(1.28) contrast(1.08) saturate(1.12) drop-shadow(0 8px 26px rgba(0,0,0,0.9)) drop-shadow(0 0 14px rgba(255,255,255,0.05))",
} as const;

export function MediaDetailView({ mediaId }: { mediaId: string }) {
  const router = useRouter();
  const client = useQueryClient();
  const { allAccounts, watchlistAccount, player, sound } = useVaultShell();
  const { copiedKey, markCopied } = useCopyFeedback<string>();

  const heroRef = useRef<HTMLDivElement>(null);
  const heroBottomRef = useRef<HTMLDivElement>(null);
  const iframeRef = useRef<HTMLIFrameElement>(null);
  const castRailRef = useRef<HTMLDivElement>(null);
  const castFadeLeftRef = useRef<HTMLDivElement>(null);
  const castFadeRightRef = useRef<HTMLDivElement>(null);
  const castBtnLeftWrapRef = useRef<HTMLDivElement>(null);
  const castBtnRightWrapRef = useRef<HTMLDivElement>(null);
  const castMaxScrollRef = useRef(0);
  const castScrollRafRef = useRef<number | null>(null);
  const searchInputRef = useRef<HTMLInputElement>(null);
  const quietTimer = useRef<number | null>(null);
  const launchToastTimer = useRef<number | null>(null);
  const launchDragStartY = useRef<number | null>(null);
  const wasFullscreenRef = useRef(false);
  const [launchDragY, setLaunchDragY] = useState(0);
  const [launchDragging, setLaunchDragging] = useState(false);
  const [launchPaused, setLaunchPaused] = useState(false);
  const [lastPlaybackAttempt, setLastPlaybackAttempt] = useState<{
    entry: LibraryCopy;
    mode: "play" | "copy";
  } | null>(null);
  const [searchQuery, setSearchQuery] = useState("");
  const [searchOpen, setSearchOpen] = useState(false);

  const [handoff] = useState(() => peekTrailerHandoff(mediaId));
  const [muted, setMuted] = useState(true);
  const [isFullscreen, setIsFullscreen] = useState(false);
  const [heroActive, setHeroActive] = useState(false);
  const [scrolledPastHero, setScrolledPastHero] = useState(false);
  const [openRelatedCardKey, setOpenRelatedCardKey] = useState<string | null>(null);
  const [canScrollCastLeft, setCanScrollCastLeft] = useState(false);
  const [canScrollCastRight, setCanScrollCastRight] = useState(false);
  const [trailerPlaying, setTrailerPlaying] = useState(false);
  const [dwellElapsed, setDwellElapsed] = useState(() => Boolean(handoff));
  const [manualTrailerEnabled, setManualTrailerEnabled] = useState(false);
  const [launchNotice, setLaunchNotice] = useState<{
    playerLabel: string;
    streamUrl: string;
    copied: boolean;
  } | null>(null);
  const reducedMotion = usePrefersReducedMotion();
  const [pendingAction, setPendingAction] = useState<{
    entryId: string;
    mode: "play" | "copy";
  } | null>(null);
  const [watchError, setWatchError] = useState<{ error: unknown; count: number } | null>(null);

  const mediaQuery = useGetMedia(mediaId, {
    query: {
      staleTime: DETAIL_STALE_TIME_MS,
      refetchOnWindowFocus: false,
    },
  });

  const enrichmentQuery = useGetMediaEnrichment(mediaId, {
    query: {
      staleTime: ENRICHMENT_STALE_TIME_MS,
      refetchOnWindowFocus: false,
    },
  });

  const playback = useCreatePlayback({
    mutation: {
      onError: (err) => {
        if (requiresReconnect(err)) {
          void client.invalidateQueries({ queryKey: getListConnectionsQueryKey() });
        }
      },
    },
  });

  const activeError = watchError?.error ?? playback.error;
  const rawError = activeError instanceof Error ? activeError.message : null;
  const needsAccounts = requiresReconnect(activeError);
  const staleCopy =
    activeError instanceof VaultError &&
    activeError.problemType === "urn:media-library:playback-copy-unavailable";
  const { visibleMessage, dismiss } = useDismissibleError(
    rawError,
    (watchError?.count ?? 0) + playback.failureCount,
  );

  const detail = mediaQuery.data;
  const movie = detail ?? (mediaQuery.isPending ? findCachedMediaSeed(client, mediaId) : undefined);
  const youtubeTrailerKey = movie?.youtubeTrailerKey ?? null;
  const trailerAllowed = !reducedMotion || manualTrailerEnabled;
  const trailerVisible =
    Boolean(youtubeTrailerKey) &&
    trailerAllowed &&
    trailerPlaying &&
    (dwellElapsed || manualTrailerEnabled);

  const initialStartSeconds =
    handoff && handoff.videoId === youtubeTrailerKey
      ? Math.max(0, Math.floor(handoff.currentTime))
      : TRAILER_INTRO_SKIP_SECONDS;

  const ambientTrailerSrc = youtubeTrailerKey
    ? `https://www.youtube-nocookie.com/embed/${youtubeTrailerKey}` +
      `?autoplay=1&mute=1&controls=0&start=${initialStartSeconds}` +
      `&playsinline=1&rel=0&modestbranding=1&iv_load_policy=3&disablekb=1&fs=0&enablejsapi=1`
    : null;

  useEffect(() => {
    if (handoff) {
      clearTrailerHandoff(mediaId);
      return;
    }
    const timer = window.setTimeout(() => setDwellElapsed(true), HERO_FANART_DWELL_MS);
    return () => window.clearTimeout(timer);
  }, [handoff, mediaId]);

  useEffect(() => {
    if (!trailerPlaying) return;
    iframeRef.current?.contentWindow?.postMessage(
      JSON.stringify({
        event: "command",
        func: scrolledPastHero ? "pauseVideo" : "playVideo",
        args: [],
      }),
      "*",
    );
  }, [scrolledPastHero, trailerPlaying]);

  useEffect(() => {
    if (!trailerAllowed || !youtubeTrailerKey) return;
    function onMessage(event: MessageEvent) {
      if (
        event.origin !== "https://www.youtube-nocookie.com" &&
        event.origin !== "https://www.youtube.com"
      ) {
        return;
      }
      if (typeof event.data !== "string") return;
      try {
        const data = JSON.parse(event.data) as {
          event?: string;
          info?: number | { playerState?: number };
        };
        const state =
          data.event === "onStateChange" && typeof data.info === "number"
            ? data.info
            : data.event === "infoDelivery" && typeof data.info === "object"
              ? data.info?.playerState
              : undefined;
        if (state === 1) {
          setTrailerPlaying(true);
        } else if (state === 0) {
          const target = iframeRef.current?.contentWindow;
          target?.postMessage(
            JSON.stringify({
              event: "command",
              func: "seekTo",
              args: [TRAILER_INTRO_SKIP_SECONDS, true],
            }),
            "*",
          );
          target?.postMessage(
            JSON.stringify({ event: "command", func: "playVideo", args: [] }),
            "*",
          );
        }
      } catch {
        // ignore non-JSON messages
      }
    }
    window.addEventListener("message", onMessage);
    return () => window.removeEventListener("message", onMessage);
  }, [trailerAllowed, youtubeTrailerKey]);

  const handleToggleFullscreen = useCallback(() => {
    const el = heroRef.current;
    if (!el) return;
    if (document.fullscreenElement === el) {
      feedback(sound, "close");
      void document.exitFullscreen().catch(() => {});
    } else if (el.requestFullscreen) {
      feedback(sound, "open");
      void el.requestFullscreen().catch(() => {});
    }
  }, [sound]);

  const setTrailerMuted = useCallback((next: boolean) => {
    setMuted(next);
    iframeRef.current?.contentWindow?.postMessage(
      JSON.stringify({ event: "command", func: next ? "mute" : "unMute", args: [] }),
      "*",
    );
  }, []);

  const handleToggleMute = useCallback(() => {
    setMuted((prev) => {
      const next = !prev;
      iframeRef.current?.contentWindow?.postMessage(
        JSON.stringify({ event: "command", func: next ? "mute" : "unMute", args: [] }),
        "*",
      );
      return next;
    });
  }, []);

  useEffect(() => {
    function onFullscreenChange() {
      const enteringFullscreen = document.fullscreenElement === heroRef.current;
      const wasFullscreen = wasFullscreenRef.current;
      wasFullscreenRef.current = enteringFullscreen;
      setIsFullscreen(enteringFullscreen);
      if (enteringFullscreen && !wasFullscreen) {
        setTrailerMuted(false);
      } else if (!enteringFullscreen && wasFullscreen) {
        setTrailerMuted(true);
      }
    }
    function onKeyDown(event: KeyboardEvent) {
      if (!trailerVisible || event.metaKey || event.ctrlKey || event.altKey) return;
      const target = event.target;
      if (target instanceof HTMLElement && target.closest(EDITABLE_FIELD_SELECTOR)) return;
      if (event.key === "f" || event.key === "F") {
        event.preventDefault();
        handleToggleFullscreen();
      } else if (event.key === "m" || event.key === "M") {
        event.preventDefault();
        handleToggleMute();
      }
    }
    document.addEventListener("fullscreenchange", onFullscreenChange);
    window.addEventListener("keydown", onKeyDown);
    return () => {
      document.removeEventListener("fullscreenchange", onFullscreenChange);
      window.removeEventListener("keydown", onKeyDown);
      if (quietTimer.current !== null) window.clearTimeout(quietTimer.current);
      if (launchToastTimer.current !== null) window.clearTimeout(launchToastTimer.current);
    };
  }, [handleToggleFullscreen, handleToggleMute, setTrailerMuted, trailerVisible]);

  useEffect(() => {
    const sentinel = heroBottomRef.current;
    if (!sentinel) return;
    const observer = new IntersectionObserver(
      ([entry]) => {
        if (entry) setScrolledPastHero(!entry.isIntersecting);
      },
      { rootMargin: "-48px 0px 0px 0px", threshold: 0 },
    );
    observer.observe(sentinel);
    return () => observer.disconnect();
  }, [movie?.id]);

  const syncCastFadeFromScroll = useCallback(() => {
    const el = castRailRef.current;
    const leftEl = castFadeLeftRef.current;
    const rightEl = castFadeRightRef.current;
    const leftBtnWrap = castBtnLeftWrapRef.current;
    const rightBtnWrap = castBtnRightWrapRef.current;
    if (!el || !leftEl || !rightEl) return;
    const maxScroll = castMaxScrollRef.current;
    if (maxScroll <= 1) {
      leftEl.style.opacity = "0";
      rightEl.style.opacity = "0";
      if (leftBtnWrap) leftBtnWrap.style.opacity = "0";
      if (rightBtnWrap) rightBtnWrap.style.opacity = "0";
      setCanScrollCastLeft(false);
      setCanScrollCastRight(false);
      return;
    }
    const FADE_RANGE_PX = 56;
    const scrollLeft = el.scrollLeft;
    const left = Math.min(1, Math.max(0, scrollLeft / FADE_RANGE_PX));
    const right = Math.min(1, Math.max(0, (maxScroll - scrollLeft) / FADE_RANGE_PX));
    leftEl.style.opacity = String(left);
    rightEl.style.opacity = String(right);
    if (leftBtnWrap) leftBtnWrap.style.opacity = String(left);
    if (rightBtnWrap) rightBtnWrap.style.opacity = String(right);
    setCanScrollCastLeft(scrollLeft > 2);
    setCanScrollCastRight(maxScroll - scrollLeft > 2);
  }, []);

  const updateCastFadeDom = useCallback(() => {
    if (castScrollRafRef.current !== null) return;
    castScrollRafRef.current = window.requestAnimationFrame(() => {
      castScrollRafRef.current = null;
      syncCastFadeFromScroll();
    });
  }, [syncCastFadeFromScroll]);

  function scrollCastRail(direction: -1 | 1) {
    const el = castRailRef.current;
    if (!el) return;
    feedback(sound, "open");
    const step = Math.max(260, Math.round(el.clientWidth * 0.75));
    el.scrollBy({ left: direction * step, behavior: "smooth" });
  }

  const castCount = enrichmentQuery.data?.cast.length ?? 0;

  useEffect(() => {
    const el = castRailRef.current;
    if (!el) return;
    const measureAndSync = () => {
      castMaxScrollRef.current = Math.max(0, el.scrollWidth - el.clientWidth);
      syncCastFadeFromScroll();
    };
    measureAndSync();
    const observer = new ResizeObserver(measureAndSync);
    observer.observe(el);
    return () => {
      observer.disconnect();
      if (castScrollRafRef.current !== null) {
        window.cancelAnimationFrame(castScrollRafRef.current);
        castScrollRafRef.current = null;
      }
    };
  }, [castCount, syncCastFadeFromScroll]);

  function wakeHeroChrome() {
    setHeroActive(true);
    if (quietTimer.current !== null) window.clearTimeout(quietTimer.current);
    quietTimer.current = window.setTimeout(() => setHeroActive(false), 2_200);
  }

  function scheduleLaunchDismiss() {
    setLaunchPaused(false);
    if (launchToastTimer.current !== null) window.clearTimeout(launchToastTimer.current);
    launchToastTimer.current = window.setTimeout(
      () => setLaunchNotice(null),
      LAUNCH_TOAST_DURATION_MS,
    );
  }

  function pauseLaunchDismiss() {
    setLaunchPaused(true);
    if (launchToastTimer.current !== null) {
      window.clearTimeout(launchToastTimer.current);
      launchToastTimer.current = null;
    }
  }

  function showLaunchNotice(playerLabel: string, streamUrl: string) {
    setLaunchNotice({ playerLabel, streamUrl, copied: false });
    scheduleLaunchDismiss();
  }

  function handlePlayCopy(entry: LibraryCopy) {
    feedback(sound, "play");
    setWatchError(null);
    setLastPlaybackAttempt({ entry, mode: "play" });
    setPendingAction({ entryId: entry.id, mode: "play" });
    const playerLabel = PLAYER_OPTIONS.find((p) => p.id === player)?.label ?? "player";
    playback.mutate(
      { data: { copyId: entry.id, intent: "PLAY" } },
      {
        onSuccess: (result) => {
          const url = absoluteStreamUrl(result.streamUrl);
          try {
            launchInPlayer(player, result.streamUrl);
          } catch (error) {
            handleWatchStatusError(error);
            return;
          }
          showLaunchNotice(playerLabel, url);
        },
        onSettled: () => setPendingAction(null),
      },
    );
  }

  function handleCopyLink(entry: LibraryCopy) {
    feedback(sound, "open");
    setWatchError(null);
    setLastPlaybackAttempt({ entry, mode: "copy" });
    setPendingAction({ entryId: entry.id, mode: "copy" });
    playback.mutate(
      { data: { copyId: entry.id, intent: "COPY" } },
      {
        onSuccess: (result) => {
          void copyStreamUrl(result.streamUrl)
            .then((status) => status === "copied" && markCopied(`copy:${entry.id}`))
            .catch((err) => {
              handleWatchStatusError(
                err instanceof Error ? err : new Error("Could not copy stream URL."),
              );
            });
        },
        onSettled: () => setPendingAction(null),
      },
    );
  }

  function handleWatchStatusError(err: unknown) {
    setWatchError((prev) => ({ error: err, count: (prev?.count ?? 0) + 1 }));
  }

  if (mediaQuery.isPending && !movie) {
    return <MediaDetailColdSkeleton />;
  }

  if (mediaQuery.error || !movie) {
    return (
      <GateStatus
        error={
          mediaQuery.error instanceof Error ? mediaQuery.error.message : "Could not load title."
        }
        onRetry={() => void mediaQuery.refetch()}
      />
    );
  }

  const displayYear =
    movie.year ?? (movie.releasedDate ? Number(movie.releasedDate.slice(0, 4)) || null : null);
  const cast = enrichmentQuery.data?.cast ?? [];
  const recommendations = enrichmentQuery.data?.recommendations ?? [];
  const similar = enrichmentQuery.data?.similar ?? [];
  const { simklUrl, imdbId, tmdbId } = detail?.externalIds ?? {};
  const accountById = new Map(allAccounts.map((a) => [a.id, a]));
  const entriesWithBadges = (detail?.entries ?? []).map((entry) => ({
    entry,
    badges: extractReleaseBadges(entry.name),
    sizeLabel: entry.sizeBytes > 0 ? formatBytes(entry.sizeBytes) : "",
  }));
  const longestSizeLabel = entriesWithBadges.reduce(
    (longest, { sizeLabel }) => (sizeLabel.length > longest.length ? sizeLabel : longest),
    "",
  );
  const specColumns = computeSpecColumns(
    entriesWithBadges.map(({ entry, badges }) => ({
      videoResolution: entry.videoResolution,
      badges,
    })),
  );

  return (
    <div className="vault-app relative min-h-dvh bg-[#08080a] text-white/90">
      {/* Option B Sticky Dock — Back left, Liquid Split Tabs ↔ Title + Watchlist/Watched center, global Search + Options right */}
      <VaultDock
        left={<DockBackButton />}
        center={
          <DetailDockMorph
            mediaId={movie.id}
            title={movie.title}
            status={movie.watchStatus}
            scrolled={scrolledPastHero && watchlistAccount?.status === "ACTIVE"}
            sound={sound}
            onError={handleWatchStatusError}
          />
        }
        right={
          <>
            <SearchPill
              value={searchQuery}
              expanded={searchOpen || searchQuery.length > 0}
              inputRef={searchInputRef}
              sound={sound}
              placeholder="Search library…"
              onExpandedChange={setSearchOpen}
              onChange={setSearchQuery}
              onSubmit={(query) => router.push(`/library?q=${encodeURIComponent(query)}`)}
            />
            <DockRightControls />
          </>
        }
      />

      <VaultPageTransition>
        <main className="flex-1 pb-12">
          {/* 1. SEAMLESS FULL-BLEED HERO (56vh) — Smoothstep top/bottom mask melt with 1680px aligned overlays */}
          <section className="relative w-full overflow-hidden">
            <VaultViewTransition
              name={
                isFullscreen || scrolledPastHero || openRelatedCardKey !== null
                  ? undefined
                  : "vault-hero"
              }
            >
              <div
                ref={heroRef}
                onPointerMove={wakeHeroChrome}
                onPointerEnter={wakeHeroChrome}
                onPointerLeave={() => {
                  if (quietTimer.current !== null) window.clearTimeout(quietTimer.current);
                  setHeroActive(false);
                }}
                className="relative h-[56vh] min-h-[400px] max-h-[580px] w-full overflow-hidden bg-[#08080a]"
              >
                <div
                  className="absolute inset-0"
                  style={
                    !isFullscreen
                      ? {
                          maskImage:
                            "linear-gradient(180deg, transparent 0%, rgb(0 0 0 / 0.18) 6%, rgb(0 0 0 / 0.52) 14%, rgb(0 0 0 / 0.84) 24%, #000 35%, #000 50%, rgb(0 0 0 / 0.86) 62%, rgb(0 0 0 / 0.58) 74%, rgb(0 0 0 / 0.24) 85%, rgb(0 0 0 / 0.05) 92%, transparent 97%)",
                          WebkitMaskImage:
                            "linear-gradient(180deg, transparent 0%, rgb(0 0 0 / 0.18) 6%, rgb(0 0 0 / 0.52) 14%, rgb(0 0 0 / 0.84) 24%, #000 35%, #000 50%, rgb(0 0 0 / 0.86) 62%, rgb(0 0 0 / 0.58) 74%, rgb(0 0 0 / 0.24) 85%, rgb(0 0 0 / 0.05) 92%, transparent 97%)",
                        }
                      : undefined
                  }
                >
                  {movie.backdropUrl ? (
                    <ArtworkImage
                      src={movie.backdropUrl}
                      artwork={HERO_BACKDROP_ARTWORK}
                      sizes={HERO_BACKDROP_SIZES}
                      alt={movie.title}
                      width={1920}
                      height={1080}
                      fetchPriority="high"
                      className="h-full w-full object-cover object-center"
                    />
                  ) : (
                    <div className="h-full w-full bg-[#0e0e11]" aria-hidden="true" />
                  )}

                  {trailerAllowed && ambientTrailerSrc && (
                    <div
                      className={`pointer-events-none absolute inset-0 overflow-hidden transition-opacity duration-1000 ease-out ${
                        trailerVisible ? "opacity-100" : "opacity-0"
                      }`}
                      aria-hidden="true"
                    >
                      <iframe
                        ref={iframeRef}
                        src={ambientTrailerSrc}
                        title={`${movie.title} trailer`}
                        tabIndex={-1}
                        allow="autoplay; encrypted-media"
                        onLoad={() => {
                          iframeRef.current?.contentWindow?.postMessage(
                            JSON.stringify({ event: "listening" }),
                            "*",
                          );
                        }}
                        className={
                          isFullscreen
                            ? "pointer-events-none h-full w-full border-0"
                            : "pointer-events-none absolute left-1/2 top-1/2 aspect-video min-h-[120%] min-w-[120%] -translate-x-1/2 -translate-y-1/2 border-0"
                        }
                      />
                    </div>
                  )}
                </div>

                {!isFullscreen && (
                  <div
                    className="pointer-events-none absolute inset-0"
                    style={{
                      background:
                        "radial-gradient(ellipse 54% 64% at 14% 88%, rgba(8,8,10,0.78) 0%, rgba(8,8,10,0.36) 46%, rgba(8,8,10,0) 78%)",
                    }}
                  />
                )}

                {/* Calm manual Play Trailer control when reduced-motion suppresses ambient autoplay */}
                {reducedMotion && !trailerVisible && youtubeTrailerKey && (
                  <div className="pointer-events-none absolute inset-x-0 top-0 z-10">
                    <div className="vault-container flex items-center justify-end pt-5">
                      <MediaControlButton
                        tier="glass"
                        disabled={manualTrailerEnabled}
                        aria-label={manualTrailerEnabled ? "Loading trailer…" : "Play trailer"}
                        title={manualTrailerEnabled ? "Loading trailer…" : "Play trailer"}
                        onClick={() => {
                          feedback(sound, "open");
                          setManualTrailerEnabled(true);
                        }}
                        className="pointer-events-auto"
                      >
                        {manualTrailerEnabled ? (
                          <LoaderCircle size={15} className="animate-spin" aria-hidden="true" />
                        ) : (
                          <Play
                            size={14}
                            fill="currentColor"
                            className="translate-x-[1px]"
                            aria-hidden="true"
                          />
                        )}
                      </MediaControlButton>
                    </div>
                  </div>
                )}

                {/* Top-Left (Mute) & Top-Right (Fullscreen) — pure symbol chrome */}
                {trailerVisible && (
                  <div
                    onFocus={wakeHeroChrome}
                    className={`pointer-events-none absolute inset-x-0 top-0 z-10 transition-opacity duration-300 focus-within:opacity-100 ${
                      heroActive ? "opacity-100" : "opacity-0"
                    }`}
                  >
                    <div
                      className={
                        isFullscreen
                          ? "flex w-full items-center justify-between px-5 pt-5"
                          : "vault-container flex items-center justify-between pt-5"
                      }
                    >
                      <MediaControlButton
                        tier="ghost"
                        aria-pressed={!muted}
                        aria-label={muted ? "Unmute trailer" : "Mute trailer"}
                        title={muted ? "Unmute trailer (M)" : "Mute trailer (M)"}
                        onClick={handleToggleMute}
                        className="pointer-events-auto"
                      >
                        {muted ? (
                          <VolumeX size={17} aria-hidden="true" />
                        ) : (
                          <Volume2 size={17} aria-hidden="true" />
                        )}
                      </MediaControlButton>

                      <MediaControlButton
                        tier="ghost"
                        aria-label={isFullscreen ? "Exit fullscreen" : "Fullscreen trailer"}
                        title={isFullscreen ? "Exit fullscreen (F)" : "Fullscreen trailer (F)"}
                        onClick={handleToggleFullscreen}
                        className="pointer-events-auto"
                      >
                        {isFullscreen ? (
                          <Minimize2 size={16} aria-hidden="true" />
                        ) : (
                          <Maximize2 size={16} aria-hidden="true" />
                        )}
                      </MediaControlButton>
                    </div>
                  </div>
                )}

                <div className={`absolute inset-x-0 bottom-0 z-10 ${isFullscreen ? "hidden" : ""}`}>
                  <div className="vault-container flex items-end justify-between gap-6 pb-8">
                    <div className="flex min-w-0 flex-col gap-3">
                      <div className="flex min-h-14 items-end">
                        <ArtworkImage
                          src={movie.logoUrl}
                          artwork={HERO_LOGO_ARTWORK}
                          sizes={HERO_LOGO_SIZES}
                          alt={movie.title}
                          width={420}
                          height={140}
                          fetchPriority="high"
                          style={HERO_LOGO_STYLE}
                          className="max-h-24 w-auto max-w-[300px] object-contain object-left sm:max-h-28 sm:max-w-[400px]"
                          fallback={
                            <h1 className="text-3xl font-semibold tracking-[-0.025em] text-white sm:text-5xl">
                              {movie.title}
                            </h1>
                          }
                        >
                          <h1 className="sr-only">{movie.title}</h1>
                        </ArtworkImage>
                      </div>

                      <div className="flex flex-wrap items-center gap-x-2 gap-y-1.5 text-[13px] tracking-[-0.005em] text-white/65">
                        {displayYear != null && displayYear > 0 ? (
                          <span className="font-medium text-white/90">{displayYear}</span>
                        ) : null}
                        {movie.certification ? (
                          <>
                            {displayYear != null && displayYear > 0 ? (
                              <span className="text-white/25">·</span>
                            ) : null}
                            <span className="rounded-full border border-white/15 px-2 py-0.5 text-[10px] font-medium tracking-wider text-white/75">
                              {movie.certification}
                            </span>
                          </>
                        ) : null}
                        {(movie.runtimeMinutes ?? 0) > 0 ? (
                          <>
                            {(displayYear != null && displayYear > 0) || movie.certification ? (
                              <span className="text-white/25">·</span>
                            ) : null}
                            <span>{formatRuntime(movie.runtimeMinutes!)}</span>
                          </>
                        ) : null}
                        {movie.genres.length > 0 ? (
                          <>
                            {(displayYear != null && displayYear > 0) ||
                            movie.certification ||
                            (movie.runtimeMinutes ?? 0) > 0 ? (
                              <span className="text-white/25">·</span>
                            ) : null}
                            <span>{movie.genres.join(" · ")}</span>
                          </>
                        ) : null}
                      </div>
                    </div>

                    {/* Bottom-Right: Watchlist + Watched toggles */}
                    <WatchStatusToggles
                      mediaId={movie.id}
                      status={movie.watchStatus}
                      sound={sound}
                      variant="hero"
                      onError={handleWatchStatusError}
                    />
                  </div>
                </div>
              </div>
            </VaultViewTransition>
            <div
              ref={heroBottomRef}
              aria-hidden="true"
              className="pointer-events-none absolute inset-x-0 bottom-0 h-28"
            />
          </section>

          {/* BELOW THE FOLD — Copies (+ DMM) & Synopsis/Director (side-by-side on lg+, stacked below) → Cast → Recommended & Similar → External Logos */}
          <div className="vault-container flex flex-col gap-12 pt-4">
            {!detail ? (
              <DetailCopiesSynopsisSkeleton />
            ) : (
              (entriesWithBadges.length > 0 || imdbId || movie.overview || movie.director) && (
                <div
                  className={
                    entriesWithBadges.length > 0 && (movie.overview || movie.director)
                      ? "grid grid-cols-1 gap-8 lg:grid-cols-2 lg:items-start lg:gap-12 xl:gap-16"
                      : "flex flex-col gap-5"
                  }
                >
                  {/* 2. PLAYABLE COPIES + ZERO-WORD DMM PILL */}
                  <MediaCopiesSection
                    title={movie.title}
                    entriesWithBadges={entriesWithBadges}
                    hasOverviewOrDirector={Boolean(movie.overview || movie.director)}
                    accountById={accountById}
                    specColumns={specColumns}
                    longestSizeLabel={longestSizeLabel}
                    imdbId={imdbId}
                    isPlaybackPending={playback.isPending}
                    pendingAction={pendingAction}
                    copiedKey={copiedKey}
                    onPlayCopy={handlePlayCopy}
                    onCopyLink={handleCopyLink}
                  />

                  {/* 3. SYNOPSIS + DIRECTOR */}
                  {(movie.overview || movie.director) && (
                    <section
                      className={entriesWithBadges.length > 0 ? "min-w-0 lg:pt-1" : "min-w-0"}
                    >
                      {movie.overview && (
                        <p className="text-pretty text-[15px] leading-[1.7] text-white/72">
                          {movie.overview}
                        </p>
                      )}
                      {movie.director && (
                        <p className="mt-3 text-[13px] text-white/58">
                          Directed by{" "}
                          <span className="font-medium text-white/85">{movie.director}</span>
                        </p>
                      )}
                    </section>
                  )}
                </div>
              )
            )}

            {/* 4. CAST RAIL & 5. RECOMMENDED / SIMILAR — matched skeleton while enrichment loads */}
            {enrichmentQuery.isPending ? (
              <DetailEnrichmentSkeleton />
            ) : (
              <>
                {cast.length > 0 && (
                  <section aria-labelledby="cast-heading">
                    <h2
                      id="cast-heading"
                      className="mb-4 text-[15px] font-medium tracking-[-0.015em] text-white/88"
                    >
                      Cast
                    </h2>

                    <div className="group/cast relative">
                      <div
                        ref={castRailRef}
                        // oxlint-disable-next-line jsx-a11y/no-noninteractive-tabindex -- scrollable region requires keyboard focus
                        tabIndex={0}
                        role="region"
                        aria-label="Cast members"
                        onScroll={updateCastFadeDom}
                        className="flex snap-x snap-proximity gap-4 overflow-x-auto overscroll-x-contain scroll-smooth pb-2 [scrollbar-width:none]"
                      >
                        {cast.map((person) => (
                          <div key={person.id} className="w-[118px] shrink-0 snap-start">
                            <div className="aspect-[3/4] w-full overflow-hidden rounded-lg border border-white/[0.06] bg-[#141417]">
                              <ArtworkImage
                                src={person.profileUrl}
                                artwork={CAST_AVATAR_ARTWORK}
                                sizes={CAST_AVATAR_SIZES}
                                alt={person.name}
                                width={200}
                                height={267}
                                loading="lazy"
                                fetchPriority="low"
                                className="h-full w-full object-cover object-top"
                                fallback={
                                  <div className="grid h-full w-full place-items-center text-lg font-medium text-white/55">
                                    {person.name.slice(0, 1)}
                                  </div>
                                }
                              />
                            </div>
                            <p className="mt-2 truncate text-[12px] font-medium text-white/85">
                              {person.name}
                            </p>
                            {person.character && (
                              <p className="truncate text-[11px] text-white/58">
                                {person.character}
                              </p>
                            )}
                          </div>
                        ))}
                      </div>

                      <div
                        ref={castFadeLeftRef}
                        aria-hidden="true"
                        style={{ opacity: 0 }}
                        className="pointer-events-none absolute inset-y-0 left-0 w-16 bg-gradient-to-r from-[#08080a] via-[#08080a]/65 to-transparent transition-opacity duration-200 ease-[cubic-bezier(0.22,1,0.36,1)]"
                      />
                      <div
                        ref={castFadeRightRef}
                        aria-hidden="true"
                        style={{ opacity: 0 }}
                        className="pointer-events-none absolute inset-y-0 right-0 w-16 bg-gradient-to-l from-[#08080a] via-[#08080a]/65 to-transparent transition-opacity duration-200 ease-[cubic-bezier(0.22,1,0.36,1)]"
                      />

                      <div
                        ref={castBtnLeftWrapRef}
                        style={{ opacity: 0 }}
                        className={`absolute left-2 top-[38%] z-10 -translate-y-1/2 transition-[opacity,transform] duration-200 ease-[cubic-bezier(0.22,1,0.36,1)] ${
                          canScrollCastLeft
                            ? "translate-x-0 scale-100"
                            : "pointer-events-none -translate-x-1 scale-[0.92]"
                        }`}
                      >
                        <MediaControlButton
                          tier="glass"
                          aria-label="Scroll cast left"
                          title="Scroll cast left"
                          aria-hidden={!canScrollCastLeft}
                          tabIndex={canScrollCastLeft ? 0 : -1}
                          onClick={() => scrollCastRail(-1)}
                          className="opacity-0 transition-[opacity,transform,background-color,border-color,color] duration-200 ease-[cubic-bezier(0.22,1,0.36,1)] group-hover/cast:opacity-100 focus-visible:opacity-100"
                        >
                          <ChevronLeft size={16} aria-hidden="true" />
                        </MediaControlButton>
                      </div>

                      <div
                        ref={castBtnRightWrapRef}
                        style={{ opacity: 0 }}
                        className={`absolute right-2 top-[38%] z-10 -translate-y-1/2 transition-[opacity,transform] duration-200 ease-[cubic-bezier(0.22,1,0.36,1)] ${
                          canScrollCastRight
                            ? "translate-x-0 scale-100"
                            : "pointer-events-none translate-x-1 scale-[0.92]"
                        }`}
                      >
                        <MediaControlButton
                          tier="glass"
                          aria-label="Scroll cast right"
                          title="Scroll cast right"
                          aria-hidden={!canScrollCastRight}
                          tabIndex={canScrollCastRight ? 0 : -1}
                          onClick={() => scrollCastRail(1)}
                          className="opacity-0 transition-[opacity,transform,background-color,border-color,color] duration-200 ease-[cubic-bezier(0.22,1,0.36,1)] group-hover/cast:opacity-100 focus-visible:opacity-100"
                        >
                          <ChevronRight size={16} aria-hidden="true" />
                        </MediaControlButton>
                      </div>
                    </div>
                  </section>
                )}

                {/* 5. RECOMMENDED & SIMILAR — in-place lazy-resolving TrailerStage */}
                <RelatedMoviesShelf
                  id="recommended-heading"
                  heading="Recommended"
                  items={recommendations}
                  sound={sound}
                  openCardKey={openRelatedCardKey}
                  onOpenCardKeyChange={setOpenRelatedCardKey}
                  onWatchStatusError={handleWatchStatusError}
                />
                <RelatedMoviesShelf
                  id="similar-heading"
                  heading="Similar"
                  items={similar}
                  sound={sound}
                  openCardKey={openRelatedCardKey}
                  onOpenCardKeyChange={setOpenRelatedCardKey}
                  onWatchStatusError={handleWatchStatusError}
                />
              </>
            )}

            {/* 6. QUIET EXTERNAL LOGO PILLS (Simkl, IMDb, TMDB) */}
            <MediaExternalLinks
              title={movie.title}
              simklUrl={simklUrl}
              imdbId={imdbId}
              tmdbId={tmdbId}
            />
          </div>
        </main>
      </VaultPageTransition>

      {/* Tasteful transient white pill confirming external player handoff */}
      <div className="pointer-events-none fixed inset-x-0 bottom-5 z-[68] flex justify-center px-4">
        <AnimatePresence>
          {launchNotice && !visibleMessage && (
            <m.div
              key={`launch-${launchNotice.streamUrl}`}
              role="status"
              aria-live="polite"
              initial={{ opacity: 0, y: 10, scale: 0.96 }}
              animate={{
                opacity: Math.max(0.25, 1 - launchDragY / 72),
                y: launchDragY,
                scale: 1,
              }}
              exit={{ opacity: 0, y: 14, scale: 0.96 }}
              transition={{ duration: launchDragging ? 0 : 0.18, ease: "easeOut" }}
              onPointerEnter={pauseLaunchDismiss}
              onPointerLeave={scheduleLaunchDismiss}
              onFocus={pauseLaunchDismiss}
              onBlur={scheduleLaunchDismiss}
              onPointerDown={(e) => {
                if ((e.target as HTMLElement).closest("button")) return;
                launchDragStartY.current = e.clientY;
                setLaunchDragging(true);
                e.currentTarget.setPointerCapture(e.pointerId);
              }}
              onPointerMove={(e) => {
                if (launchDragStartY.current === null) return;
                setLaunchDragY(Math.max(0, e.clientY - launchDragStartY.current));
              }}
              onPointerUp={() => {
                if (launchDragStartY.current === null) return;
                const shouldDismiss = launchDragY > 26;
                launchDragStartY.current = null;
                setLaunchDragging(false);
                setLaunchDragY(0);
                if (shouldDismiss) setLaunchNotice(null);
              }}
              onPointerCancel={() => {
                launchDragStartY.current = null;
                setLaunchDragging(false);
                setLaunchDragY(0);
              }}
              className="pointer-events-auto relative inline-flex touch-none select-none items-center gap-2.5 overflow-hidden rounded-full bg-white px-3.5 py-1.5 text-[12.5px] font-medium text-zinc-950 shadow-[0_14px_40px_rgba(0,0,0,0.65)]"
            >
              <span
                aria-hidden="true"
                className="vault-toast-countdown pointer-events-none absolute inset-x-3 bottom-0 h-[1.5px] rounded-full bg-zinc-950/25"
                style={{ animationPlayState: launchPaused ? "paused" : "running" }}
              />
              <span>Opening in {launchNotice.playerLabel}</span>
              <span className="h-3 w-px bg-zinc-950/15" aria-hidden="true" />
              <button
                type="button"
                onClick={() => {
                  feedback(sound, "open");
                  void copyStreamUrl(launchNotice.streamUrl)
                    .then((status) => {
                      if (status !== "copied") return;
                      setLaunchNotice((prev) => (prev ? { ...prev, copied: true } : null));
                      scheduleLaunchDismiss();
                    })
                    .catch((err) => {
                      setLaunchNotice(null);
                      handleWatchStatusError(
                        err instanceof Error ? err : new Error("Could not copy stream URL."),
                      );
                    });
                }}
                className="inline-flex cursor-pointer items-center gap-1 rounded-full px-1.5 py-0.5 text-[12px] font-semibold text-zinc-950/75 transition-colors hover:bg-zinc-950/[0.07] hover:text-zinc-950"
              >
                {launchNotice.copied ? (
                  <>
                    <Check size={12} aria-hidden="true" />
                    <span>Copied</span>
                  </>
                ) : (
                  <>
                    <Copy size={12} aria-hidden="true" />
                    <span>Copy link</span>
                  </>
                )}
              </button>
            </m.div>
          )}
        </AnimatePresence>
      </div>

      <ErrorToast
        message={visibleMessage}
        diagnostics={visibleMessage && !needsAccounts ? formatErrorDiagnostics(activeError) : null}
        actionLabel={needsAccounts ? "Accounts" : staleCopy ? "Refresh copies" : undefined}
        onRetry={
          needsAccounts
            ? () => router.push("/account")
            : staleCopy
              ? () => {
                  dismiss();
                  void mediaQuery.refetch();
                  void client.invalidateQueries({
                    queryKey: getListLibraryMoviesInfiniteQueryKey(),
                  });
                }
              : !watchError && playback.error && lastPlaybackAttempt
                ? () => {
                    if (lastPlaybackAttempt.mode === "play") {
                      handlePlayCopy(lastPlaybackAttempt.entry);
                    } else {
                      handleCopyLink(lastPlaybackAttempt.entry);
                    }
                  }
                : undefined
        }
        onDismiss={() => {
          setWatchError(null);
          dismiss();
        }}
      />
    </div>
  );
}
