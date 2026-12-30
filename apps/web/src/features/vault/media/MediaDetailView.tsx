"use client";

import { useCallback, useEffect, useRef, useState, useSyncExternalStore } from "react";
import { useRouter } from "next/navigation";
import { type QueryClient, useQueryClient } from "@tanstack/react-query";
import { AnimatePresence, m } from "motion/react";
import {
  ArrowUpRight,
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
import { VaultError, formatErrorDiagnostics } from "@/lib/http";
import {
  getListConnectionsQueryKey,
  getListMediaInfiniteQueryKey,
  useCreatePlayback,
  useGetMedia,
  useGetMediaEnrichment,
} from "@/lib/api/vault";
import type { Media, MediaDetail, MediaEntry, WatchlistMedia } from "@/lib/api/vault.schemas";
import { resolveArtworkSources } from "../lib/artwork";
import { feedback } from "../lib/feedback";
import {
  PLAYER_OPTIONS,
  absoluteStreamUrl,
  extractReleaseBadges,
  formatBytes,
  launchInPlayer,
} from "../lib/preferences";
import { clearTrailerHandoff, peekTrailerHandoff } from "../lib/trailerHandoff";
import { useCopyFeedback } from "../lib/useCopyFeedback";
import { useDismissibleError } from "../lib/useDismissibleError";
import { DockRightControls } from "../shell/DockRightControls";
import { DockBackButton, SearchPill, VaultDock, VaultTabs } from "../shell/ShelfControls";
import { useVaultShell } from "../shell/VaultShellContext";
import { ProviderLogo } from "../ui/BrandLogos";
import { ErrorToast } from "../ui/ErrorToast";
import { GateStatus } from "../ui/GateStatus";
import { VaultPageTransition, VaultViewTransition } from "../ui/VaultViewTransition";
import { DetailDockMorph } from "./DetailDockMorph";
import { MediaControlButton } from "./MediaControlButton";
import { computeSpecColumns, ReleaseSpecGlyphs } from "./MediaSpecGlyphs";
import { RelatedMoviesShelf } from "./RelatedMoviesShelf";
import { WatchStatusToggles } from "./WatchStatusToggles";

const TRAILER_INTRO_SKIP_SECONDS = 5;
const HERO_FANART_DWELL_MS = 1_500;
const DETAIL_STALE_TIME_MS = 60_000;
const ENRICHMENT_STALE_TIME_MS = 30 * 60_000;
const LAUNCH_TOAST_DURATION_MS = 5_000;
const EDITABLE_FIELD_SELECTOR = "input, textarea, select, [contenteditable]";

const REDUCED_MOTION_QUERY = "(prefers-reduced-motion: reduce)";

function subscribeReducedMotion(onStoreChange: () => void): () => void {
  const mq = window.matchMedia(REDUCED_MOTION_QUERY);
  mq.addEventListener("change", onStoreChange);
  return () => mq.removeEventListener("change", onStoreChange);
}

function getReducedMotionSnapshot(): boolean {
  return window.matchMedia(REDUCED_MOTION_QUERY).matches;
}

function getReducedMotionServerSnapshot(): boolean {
  return false;
}

function formatRuntime(minutes: number): string {
  const hrs = Math.floor(minutes / 60);
  const mins = minutes % 60;
  if (hrs === 0) return `${mins}m`;
  if (mins === 0) return `${hrs}h`;
  return `${hrs}h ${mins}m`;
}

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

function findCachedMediaSeed(client: QueryClient, mediaId: string): MediaDetail | undefined {
  const libraryQueries = client.getQueriesData<{ pages?: Array<{ items?: Media[] }> }>({
    queryKey: getListMediaInfiniteQueryKey(),
  });
  for (const [, data] of libraryQueries) {
    for (const page of data?.pages ?? []) {
      const hit = page.items?.find((item) => item.id === mediaId);
      if (hit) {
        return {
          id: hit.id,
          type: hit.type,
          title: hit.title,
          backdropUrl: hit.backdropUrl,
          logoUrl: hit.logoUrl,
          youtubeTrailerKey: hit.youtubeTrailerKey,
          watchStatus: hit.watchStatus,
          watched: hit.watched,
          releasedDate: hit.releasedDate,
          runtimeMinutes: hit.runtimeMinutes,
          genres: hit.genres,
          entries: [],
          externalIds: {},
        };
      }
    }
  }

  const watchlistQueries = client.getQueriesData<{ pages?: Array<{ items?: WatchlistMedia[] }> }>({
    queryKey: ["watchlist"],
  });
  for (const [, data] of watchlistQueries) {
    for (const page of data?.pages ?? []) {
      const hit = page.items?.find((item) => item.mediaId === mediaId);
      if (hit) {
        return {
          id: hit.mediaId,
          type: "movie",
          title: hit.title,
          backdropUrl: hit.backdropUrl,
          logoUrl: hit.logoUrl,
          youtubeTrailerKey: hit.youtubeTrailerKey,
          watchStatus: "PLAN_TO_WATCH",
          watched: false,
          releasedDate: hit.releasedDate,
          runtimeMinutes: hit.runtimeMinutes,
          genres: hit.genres,
          entries: [],
          externalIds: {},
        };
      }
    }
  }

  return undefined;
}

function DetailCopiesSynopsisSkeleton() {
  return (
    <div
      aria-hidden="true"
      className="grid grid-cols-1 gap-8 lg:grid-cols-2 lg:items-start lg:gap-12 xl:gap-16"
    >
      <div className="flex flex-col gap-2.5">
        <div className="h-[50px] w-full rounded-xl border border-white/[0.04] bg-[#141417]/75" />
        <div className="h-[50px] w-full rounded-xl border border-white/[0.04] bg-[#141417]/55" />
      </div>
      <div className="flex flex-col gap-2.5 lg:pt-1">
        <div className="h-3.5 w-full rounded-full bg-white/[0.06]" />
        <div className="h-3.5 w-[92%] rounded-full bg-white/[0.05]" />
        <div className="h-3.5 w-[74%] rounded-full bg-white/[0.04]" />
        <div className="mt-2 h-3 w-40 rounded-full bg-white/[0.05]" />
      </div>
    </div>
  );
}

function DetailEnrichmentSkeleton() {
  return (
    <div aria-hidden="true" className="flex flex-col gap-12">
      <div>
        <div className="mb-4 h-4 w-12 rounded-full bg-white/[0.07]" />
        <div className="flex gap-4 overflow-hidden pb-2">
          {Array.from({ length: 8 }, (_, idx) => (
            <div key={idx} className="w-[118px] shrink-0">
              <div className="aspect-[3/4] w-full rounded-lg border border-white/[0.05] bg-[#141417]" />
              <div className="mt-2 h-3 w-20 rounded-full bg-white/[0.06]" />
              <div className="mt-1.5 h-2.5 w-14 rounded-full bg-white/[0.04]" />
            </div>
          ))}
        </div>
      </div>

      <div>
        <div className="mb-4 h-4 w-28 rounded-full bg-white/[0.07]" />
        <div className="grid grid-cols-1 gap-[var(--shelf-space)] sm:grid-cols-2 lg:grid-cols-3">
          {Array.from({ length: 3 }, (_, idx) => (
            <div
              key={idx}
              className="aspect-video w-full rounded-lg border border-white/[0.05] bg-[#141417]"
            />
          ))}
        </div>
      </div>
    </div>
  );
}

function MediaDetailColdSkeleton() {
  return (
    <div
      className="vault-app relative min-h-dvh bg-[#08080a] text-white/90"
      aria-busy="true"
      aria-label="Loading title"
    >
      <VaultDock left={<DockBackButton />} center={<VaultTabs />} right={<DockRightControls />} />
      <VaultPageTransition>
        <main className="flex-1 pb-12">
          <section className="relative w-full overflow-hidden">
            <div className="relative h-[56vh] min-h-[400px] max-h-[580px] w-full overflow-hidden bg-[#0b0b0d]">
              <div className="absolute inset-x-0 bottom-0 z-10">
                <div className="vault-container flex items-end justify-between gap-6 pb-8">
                  <div className="flex flex-col gap-3">
                    <div className="h-12 w-64 rounded-lg bg-white/[0.07] sm:h-14 sm:w-80" />
                    <div className="h-3.5 w-52 rounded-full bg-white/[0.05]" />
                  </div>
                  <div className="flex items-center gap-2">
                    <div className="h-9 w-9 rounded-full border border-white/[0.08] bg-white/[0.05]" />
                    <div className="h-9 w-9 rounded-full border border-white/[0.08] bg-white/[0.05]" />
                  </div>
                </div>
              </div>
            </div>
          </section>

          <div className="vault-container flex flex-col gap-12 pt-4">
            <DetailCopiesSynopsisSkeleton />
            <DetailEnrichmentSkeleton />
          </div>
        </main>
      </VaultPageTransition>
    </div>
  );
}

const HERO_BACKDROP_PROXY_WIDTH = 1600;
const HERO_LOGO_PROXY_WIDTH = 640;
const CAST_AVATAR_WIDTH = 240;
const CAST_AVATAR_HEIGHT = 320;
const CAST_AVATAR_QUALITY = 82;

function HeroBackdropImage({ backdropUrl, title }: { backdropUrl: string; title: string }) {
  const [primaryFailedFor, setPrimaryFailedFor] = useState<string | null>(null);
  const resolved = resolveArtworkSources(backdropUrl, { width: HERO_BACKDROP_PROXY_WIDTH });
  const usingFallback = Boolean(resolved.fallback && primaryFailedFor === backdropUrl);
  const src = usingFallback ? (resolved.fallback ?? backdropUrl) : resolved.primary;

  return (
    /* eslint-disable-next-line @next/next/no-img-element */
    <img
      src={src}
      alt={title}
      width={1920}
      height={1080}
      fetchPriority="high"
      decoding="async"
      className="h-full w-full object-cover object-center"
      onError={() => {
        if (!usingFallback && resolved.fallback) {
          setPrimaryFailedFor(backdropUrl);
        }
      }}
    />
  );
}

function CastPortraitImage({ profileUrl, name }: { profileUrl: string; name: string }) {
  const [primaryFailedFor, setPrimaryFailedFor] = useState<string | null>(null);
  const resolved = resolveArtworkSources(profileUrl, {
    width: CAST_AVATAR_WIDTH,
    height: CAST_AVATAR_HEIGHT,
    fit: "cover",
    align: "attention",
    quality: CAST_AVATAR_QUALITY,
  });
  const usingFallback = Boolean(resolved.fallback && primaryFailedFor === profileUrl);
  const src = usingFallback ? (resolved.fallback ?? profileUrl) : resolved.primary;

  return (
    /* eslint-disable-next-line @next/next/no-img-element */
    <img
      src={src}
      alt={name}
      width={200}
      height={267}
      loading="lazy"
      fetchPriority="low"
      decoding="async"
      className="h-full w-full object-cover object-top"
      onError={() => {
        if (!usingFallback && resolved.fallback) {
          setPrimaryFailedFor(profileUrl);
        }
      }}
    />
  );
}

function HeroTitleLogo({ logoUrl, title }: { logoUrl?: string | null; title: string }) {
  const [primaryFailedFor, setPrimaryFailedFor] = useState<string | null>(null);
  const [failedFor, setFailedFor] = useState<string | null>(null);

  const resolved = logoUrl
    ? resolveArtworkSources(logoUrl, { width: HERO_LOGO_PROXY_WIDTH, trim: 10 })
    : null;
  const usingFallback = Boolean(resolved?.fallback && logoUrl && primaryFailedFor === logoUrl);
  const src = resolved
    ? usingFallback
      ? (resolved.fallback ?? undefined)
      : resolved.primary
    : undefined;
  const failed = logoUrl != null && failedFor === logoUrl;

  if (!src || failed) {
    return (
      <h1 className="text-3xl font-semibold tracking-[-0.025em] text-white sm:text-5xl">{title}</h1>
    );
  }

  return (
    <>
      <h1 className="sr-only">{title}</h1>
      {/* eslint-disable-next-line @next/next/no-img-element */}
      <img
        src={src}
        alt={title}
        width={420}
        height={140}
        fetchPriority="high"
        style={{
          filter:
            "brightness(1.28) contrast(1.08) saturate(1.12) drop-shadow(0 8px 26px rgba(0,0,0,0.9)) drop-shadow(0 0 14px rgba(255,255,255,0.05))",
        }}
        className="max-h-24 w-auto max-w-[300px] object-contain object-left sm:max-h-28 sm:max-w-[400px]"
        onError={() => {
          if (!usingFallback && resolved?.fallback && logoUrl) {
            setPrimaryFailedFor(logoUrl);
          } else if (logoUrl) {
            setFailedFor(logoUrl);
          }
        }}
      />
    </>
  );
}

export function MediaDetailView({ mediaId }: { mediaId: string }) {
  const router = useRouter();
  const client = useQueryClient();
  const { debridAccounts, player, sound } = useVaultShell();
  const { copiedKey, markCopied } = useCopyFeedback<string>();

  const heroRef = useRef<HTMLDivElement>(null);
  const heroBottomRef = useRef<HTMLDivElement>(null);
  const iframeRef = useRef<HTMLIFrameElement>(null);
  const castRailRef = useRef<HTMLDivElement>(null);
  const castFadeLeftRef = useRef<HTMLDivElement>(null);
  const castFadeRightRef = useRef<HTMLDivElement>(null);
  const castBtnLeftWrapRef = useRef<HTMLDivElement>(null);
  const castBtnRightWrapRef = useRef<HTMLDivElement>(null);
  const searchInputRef = useRef<HTMLInputElement>(null);
  const quietTimer = useRef<number | null>(null);
  const launchToastTimer = useRef<number | null>(null);
  const launchDragStartY = useRef<number | null>(null);
  const wasFullscreenRef = useRef(false);
  const [launchDragY, setLaunchDragY] = useState(0);
  const [launchDragging, setLaunchDragging] = useState(false);
  const [launchPaused, setLaunchPaused] = useState(false);
  const [lastPlaybackAttempt, setLastPlaybackAttempt] = useState<{
    entry: MediaEntry;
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
  const reducedMotion = useSyncExternalStore(
    subscribeReducedMotion,
    getReducedMotionSnapshot,
    getReducedMotionServerSnapshot,
  );
  const [pendingAction, setPendingAction] = useState<{
    entryId: string;
    mode: "play" | "copy";
  } | null>(null);
  const [watchError, setWatchError] = useState<{ error: unknown; count: number } | null>(null);

  const mediaQuery = useGetMedia(mediaId, {
    query: {
      staleTime: DETAIL_STALE_TIME_MS,
      refetchOnWindowFocus: false,
      placeholderData: () => findCachedMediaSeed(client, mediaId),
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
        if (err instanceof VaultError && err.status === 409) {
          void client.invalidateQueries({ queryKey: getListConnectionsQueryKey() });
        }
      },
    },
  });

  const activeError = watchError?.error ?? playback.error;
  const rawError = activeError instanceof Error ? activeError.message : null;
  const needsAccounts =
    activeError instanceof VaultError && (activeError.status === 403 || activeError.status === 409);
  const { visibleMessage, dismiss } = useDismissibleError(
    rawError,
    (watchError?.count ?? 0) + playback.failureCount,
  );

  const movie = mediaQuery.data;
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

  const updateCastFadeDom = useCallback(() => {
    const el = castRailRef.current;
    const leftEl = castFadeLeftRef.current;
    const rightEl = castFadeRightRef.current;
    const leftBtnWrap = castBtnLeftWrapRef.current;
    const rightBtnWrap = castBtnRightWrapRef.current;
    if (!el || !leftEl || !rightEl) return;
    const maxScroll = el.scrollWidth - el.clientWidth;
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
    const left = Math.min(1, Math.max(0, el.scrollLeft / FADE_RANGE_PX));
    const right = Math.min(1, Math.max(0, (maxScroll - el.scrollLeft) / FADE_RANGE_PX));
    leftEl.style.opacity = String(left);
    rightEl.style.opacity = String(right);
    if (leftBtnWrap) leftBtnWrap.style.opacity = String(left);
    if (rightBtnWrap) rightBtnWrap.style.opacity = String(right);
    setCanScrollCastLeft(el.scrollLeft > 2);
    setCanScrollCastRight(maxScroll - el.scrollLeft > 2);
  }, []);

  function scrollCastRail(direction: -1 | 1) {
    const el = castRailRef.current;
    if (!el) return;
    feedback(sound, "open");
    const step = Math.max(260, Math.round(el.clientWidth * 0.75));
    el.scrollBy({ left: direction * step, behavior: "smooth" });
  }

  const castCount = enrichmentQuery.data?.cast.length ?? 0;

  useEffect(() => {
    updateCastFadeDom();
    const el = castRailRef.current;
    if (!el) return;
    const observer = new ResizeObserver(updateCastFadeDom);
    observer.observe(el);
    return () => observer.disconnect();
  }, [castCount, updateCastFadeDom]);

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

  async function copyStreamUrl(streamPath: string): Promise<void> {
    const url = absoluteStreamUrl(streamPath);
    if (navigator.clipboard?.writeText) {
      await navigator.clipboard.writeText(url);
      return;
    }
    window.prompt("Stream URL", url);
  }

  function handlePlayCopy(entry: MediaEntry) {
    feedback(sound, "play");
    setWatchError(null);
    setLastPlaybackAttempt({ entry, mode: "play" });
    setPendingAction({ entryId: entry.id, mode: "play" });
    const playerLabel = PLAYER_OPTIONS.find((p) => p.id === player)?.label ?? "player";
    playback.mutate(
      { data: { entryId: entry.id, intent: "PLAY" } },
      {
        onSuccess: (result) => {
          const url = absoluteStreamUrl(result.streamUrl);
          launchInPlayer(player, result.streamUrl);
          showLaunchNotice(playerLabel, url);
        },
        onSettled: () => setPendingAction(null),
      },
    );
  }

  function handleCopyLink(entry: MediaEntry) {
    feedback(sound, "open");
    setWatchError(null);
    setLastPlaybackAttempt({ entry, mode: "copy" });
    setPendingAction({ entryId: entry.id, mode: "copy" });
    playback.mutate(
      { data: { entryId: entry.id, intent: "COPY" } },
      {
        onSuccess: (result) => {
          void copyStreamUrl(result.streamUrl)
            .then(() => markCopied(`copy:${entry.id}`))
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
  const { simklUrl, imdbId, tmdbId } = movie.externalIds;
  const hasExternalLinks = Boolean(simklUrl || imdbId || tmdbId);
  const debridAccountById = new Map(debridAccounts.map((a) => [a.id, a]));
  const entriesWithBadges = movie.entries.map((entry) => ({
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
            scrolled={scrolledPastHero}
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
                    <HeroBackdropImage backdropUrl={movie.backdropUrl} title={movie.title} />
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
                        <HeroTitleLogo logoUrl={movie.logoUrl} title={movie.title} />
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
            {mediaQuery.isPlaceholderData ? (
              <DetailCopiesSynopsisSkeleton />
            ) : (
              (movie.entries.length > 0 || imdbId || movie.overview || movie.director) && (
                <div
                  className={
                    movie.entries.length > 0 && (movie.overview || movie.director)
                      ? "grid grid-cols-1 gap-8 lg:grid-cols-2 lg:items-start lg:gap-12 xl:gap-16"
                      : "flex flex-col gap-5"
                  }
                >
                  {/* 2. PLAYABLE COPIES + ZERO-WORD DMM PILL */}
                  {(movie.entries.length > 0 || imdbId) && (
                    <section
                      aria-label="Copies"
                      className={`flex flex-col gap-2.5 ${
                        movie.entries.length > 0 && (movie.overview || movie.director)
                          ? "min-w-0"
                          : "max-w-[660px]"
                      }`}
                    >
                      {entriesWithBadges.map(({ entry, badges, sizeLabel }) => {
                        const account = debridAccountById.get(entry.connectionId);
                        const isOpening =
                          playback.isPending &&
                          pendingAction?.entryId === entry.id &&
                          pendingAction.mode === "play";
                        const isCopying =
                          playback.isPending &&
                          pendingAction?.entryId === entry.id &&
                          pendingAction.mode === "copy";
                        const playCopied = copiedKey === `play:${entry.id}`;
                        const copied = copiedKey === `copy:${entry.id}`;
                        const tooltip = account
                          ? `${entry.name} · ${account.accountName}`
                          : entry.name;

                        return (
                          <div
                            key={entry.id}
                            className="group flex items-center justify-between gap-3 rounded-xl border border-white/[0.06] bg-transparent px-2.5 py-2 transition-[background-color,border-color] duration-150 hover:border-white/[0.15] hover:bg-white/[0.045]"
                          >
                            <button
                              type="button"
                              disabled={playback.isPending}
                              onClick={() => handlePlayCopy(entry)}
                              title={tooltip}
                              aria-label={`Play ${tooltip}`}
                              className="flex min-w-0 flex-1 cursor-pointer items-center gap-3 text-left disabled:opacity-60"
                            >
                              <span className="grid h-8 w-8 shrink-0 place-items-center rounded-full bg-white/[0.09] text-white/85 transition-[transform,background-color,color] duration-150 group-hover:scale-[1.04] group-hover:bg-white group-hover:text-zinc-950">
                                {isOpening ? (
                                  <LoaderCircle
                                    size={13}
                                    className="animate-spin"
                                    aria-hidden="true"
                                  />
                                ) : playCopied ? (
                                  <Check size={13} aria-hidden="true" />
                                ) : (
                                  <Play
                                    size={12}
                                    fill="currentColor"
                                    className="translate-x-[1px]"
                                    aria-hidden="true"
                                  />
                                )}
                              </span>

                              <div className="flex min-w-0 flex-1 items-center gap-3">
                                <ReleaseSpecGlyphs
                                  resolution={entry.videoResolution}
                                  badges={badges}
                                  columns={specColumns}
                                />
                                {longestSizeLabel && (
                                  <span className="inline-grid shrink-0 text-[12px] tabular-nums text-white/60">
                                    <span
                                      aria-hidden="true"
                                      className="invisible col-start-1 row-start-1 select-none whitespace-nowrap"
                                    >
                                      {longestSizeLabel}
                                    </span>
                                    <span className="col-start-1 row-start-1 whitespace-nowrap text-right">
                                      {sizeLabel}
                                    </span>
                                  </span>
                                )}
                                <span className="min-w-0 flex-1 truncate text-[12.5px] text-white/50 transition-colors group-hover:text-white/75">
                                  {entry.name}
                                </span>
                              </div>

                              {account && (
                                <span
                                  title={`${account.providerLabel} · ${account.accountName}`}
                                  className="inline-flex shrink-0 opacity-70 transition-opacity group-hover:opacity-95"
                                >
                                  <ProviderLogo
                                    logoUrl={account.logoUrl}
                                    label={account.providerLabel}
                                    size={14}
                                  />
                                </span>
                              )}
                            </button>

                            <button
                              type="button"
                              disabled={playback.isPending}
                              aria-label="Copy stream URL"
                              title={copied ? "Copied stream URL" : "Copy stream URL"}
                              onClick={() => handleCopyLink(entry)}
                              className="grid h-8 w-8 shrink-0 cursor-pointer place-items-center rounded-full text-white/55 transition-[background-color,color,transform] duration-150 hover:bg-white/[0.1] hover:text-white active:scale-[0.94] disabled:opacity-50"
                            >
                              {isCopying ? (
                                <LoaderCircle
                                  size={13}
                                  className="animate-spin"
                                  aria-hidden="true"
                                />
                              ) : (
                                <span className="inline-grid place-items-center">
                                  <Copy
                                    size={13}
                                    aria-hidden="true"
                                    className={`col-start-1 row-start-1 transition-[opacity,transform] duration-[180ms] ease-[cubic-bezier(0.22,1,0.36,1)] ${
                                      copied ? "scale-75 opacity-0" : "scale-100 opacity-100"
                                    }`}
                                  />
                                  <Check
                                    size={13}
                                    aria-hidden="true"
                                    className={`col-start-1 row-start-1 text-emerald-300 transition-[opacity,transform] duration-[180ms] ease-[cubic-bezier(0.22,1,0.36,1)] ${
                                      copied ? "scale-100 opacity-100" : "scale-75 opacity-0"
                                    }`}
                                  />
                                </span>
                              )}
                            </button>
                          </div>
                        );
                      })}

                      {imdbId && (
                        <div className={movie.entries.length > 0 ? "pt-2" : ""}>
                          <a
                            href={`https://debridmediamanager.com/movie/${imdbId}`}
                            target="_blank"
                            rel="noreferrer"
                            aria-label={`Open ${movie.title} on Debrid Media Manager`}
                            title="Open in Debrid Media Manager"
                            className="group inline-flex h-9 items-center gap-2 rounded-full border border-white/[0.10] bg-white/[0.03] px-3.5 no-underline transition-[background-color,border-color] duration-150 hover:border-white/[0.24] hover:bg-white/[0.08]"
                          >
                            {/* eslint-disable-next-line @next/next/no-img-element */}
                            <img
                              src="/logos/dmm.svg"
                              alt="DMM"
                              width={15}
                              height={15}
                              className="opacity-80 transition-opacity duration-150 group-hover:opacity-100"
                            />
                            <ArrowUpRight
                              size={13}
                              aria-hidden="true"
                              className="text-white/55 transition-[transform,color] duration-150 group-hover:translate-x-[1px] group-hover:-translate-y-[1px] group-hover:text-white/90"
                            />
                          </a>
                        </div>
                      )}
                    </section>
                  )}

                  {/* 3. SYNOPSIS + DIRECTOR */}
                  {(movie.overview || movie.director) && (
                    <section className={movie.entries.length > 0 ? "min-w-0 lg:pt-1" : "min-w-0"}>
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
                              {person.profileUrl ? (
                                <CastPortraitImage
                                  profileUrl={person.profileUrl}
                                  name={person.name}
                                />
                              ) : (
                                <div className="grid h-full w-full place-items-center text-lg font-medium text-white/55">
                                  {person.name.slice(0, 1)}
                                </div>
                              )}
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
            {hasExternalLinks && (
              <footer className="flex items-center gap-2 pt-2">
                {simklUrl && (
                  <a
                    href={simklUrl}
                    target="_blank"
                    rel="noreferrer"
                    aria-label={`View ${movie.title} on Simkl`}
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
                    aria-label={`View ${movie.title} on IMDb`}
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
                    aria-label={`View ${movie.title} on TMDB`}
                    title="View on TMDB"
                    className="inline-flex h-8 items-center gap-1.5 rounded-full border border-white/[0.09] bg-white/[0.04] px-2.5 opacity-70 no-underline transition-[background-color,border-color,opacity] duration-150 hover:border-white/20 hover:bg-white/[0.1] hover:opacity-100"
                  >
                    <TmdbBadge />
                    <ArrowUpRight size={12} className="text-white/55" aria-hidden="true" />
                  </a>
                )}
              </footer>
            )}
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
                    .then(() => {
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
        actionLabel={needsAccounts ? "Accounts" : undefined}
        onRetry={
          needsAccounts
            ? () => router.push("/account")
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
