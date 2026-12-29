"use client";

import { useEffect, useRef, useState, useSyncExternalStore } from "react";
import Link from "next/link";
import { useRouter } from "next/navigation";
import { useQueryClient } from "@tanstack/react-query";
import {
  ArrowLeft,
  ArrowUpRight,
  Check,
  Copy,
  Maximize2,
  Minimize2,
  Play,
  Volume2,
  VolumeX,
} from "lucide-react";
import { VaultError, formatErrorDiagnostics } from "@/lib/http";
import {
  getListConnectionsQueryKey,
  useCreatePlayback,
  useGetMedia,
  useGetMediaEnrichment,
} from "@/lib/api/vault";
import type { MediaEntry, RecommendedMovie } from "@/lib/api/vault.schemas";
import { feedback } from "../lib/feedback";
import { extractReleaseBadges, formatBytes, launchInPlayer } from "../lib/preferences";
import { useCopyFeedback } from "../lib/useCopyFeedback";
import { useDismissibleError } from "../lib/useDismissibleError";
import { DockRightControls } from "../shell/DockRightControls";
import { VaultTabs } from "../shell/ShelfControls";
import { useVaultShell } from "../shell/VaultShellContext";
import { ProviderLogo } from "../ui/BrandLogos";
import { ErrorToast } from "../ui/ErrorToast";
import { GateStatus } from "../ui/GateStatus";
import { ReleaseSpecGlyphs } from "./MediaSpecGlyphs";
import { WatchStatusToggles } from "./WatchStatusToggles";

const TRAILER_INTRO_SKIP_SECONDS = 5;
const HERO_FANART_DWELL_MS = 1_500;
const DETAIL_STALE_TIME_MS = 60_000;
const ENRICHMENT_STALE_TIME_MS = 30 * 60_000;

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

function RelatedMoviesSection({
  id,
  heading,
  items,
  sound,
}: {
  id: string;
  heading: string;
  items: RecommendedMovie[];
  sound: boolean;
}) {
  if (items.length === 0) return null;
  return (
    <section aria-labelledby={id}>
      <h2 id={id} className="mb-4 text-[15px] font-medium tracking-[-0.015em] text-white/88">
        {heading}
      </h2>

      <div className="grid grid-cols-1 gap-4 sm:grid-cols-2 lg:grid-cols-3">
        {items.map((item) => (
          <Link
            key={item.simklId}
            href={`/media/simkl/movie/${item.simklId}`}
            onClick={() => feedback(sound, "open")}
            className="group relative aspect-video w-full overflow-hidden rounded-lg border border-white/[0.06] bg-[#141417] text-left no-underline transition duration-200 hover:scale-[1.015] hover:border-white/20"
          >
            {item.backdropUrl ? (
              /* eslint-disable-next-line @next/next/no-img-element */
              <img
                src={item.backdropUrl}
                alt={item.title}
                width={640}
                height={360}
                loading="lazy"
                decoding="async"
                className="h-full w-full object-cover transition duration-300 group-hover:scale-[1.03]"
              />
            ) : (
              <div className="h-full w-full bg-[#141417]" aria-hidden="true" />
            )}
            <div className="cinema-card-scrim" aria-hidden="true" />
            {item.logoUrl ? (
              <div className="cinema-card-logo-wrap" aria-hidden="true">
                {/* eslint-disable-next-line @next/next/no-img-element */}
                <img
                  src={item.logoUrl}
                  alt=""
                  width={240}
                  height={90}
                  loading="lazy"
                  decoding="async"
                  className="cinema-card-logo"
                />
              </div>
            ) : (
              <div className="absolute inset-x-0 bottom-0 p-3">
                <span className="text-[13px] font-medium text-white/90">{item.title}</span>
              </div>
            )}
          </Link>
        ))}
      </div>
    </section>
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
  const quietTimer = useRef<number | null>(null);

  const [muted, setMuted] = useState(true);
  const [isFullscreen, setIsFullscreen] = useState(false);
  const [heroActive, setHeroActive] = useState(false);
  const [scrolledPastHero, setScrolledPastHero] = useState(false);
  const [castFade, setCastFade] = useState<{ left: number; right: number }>({
    left: 0,
    right: 0,
  });
  const [trailerPlaying, setTrailerPlaying] = useState(false);
  const [dwellElapsed, setDwellElapsed] = useState(false);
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
    },
  });

  const enrichmentQuery = useGetMediaEnrichment(mediaId, {
    query: {
      enabled: Boolean(mediaQuery.data),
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
  const needsSimklAccounts =
    watchError?.error instanceof VaultError &&
    (watchError.error.status === 403 || watchError.error.status === 409);
  const { visibleMessage, dismiss } = useDismissibleError(
    rawError,
    (watchError?.count ?? 0) + playback.failureCount,
  );

  const movie = mediaQuery.data;
  const youtubeTrailerKey = movie?.youtubeTrailerKey ?? null;
  const trailerVisible = Boolean(youtubeTrailerKey) && trailerPlaying && dwellElapsed;

  const ambientTrailerSrc = youtubeTrailerKey
    ? `https://www.youtube-nocookie.com/embed/${youtubeTrailerKey}` +
      `?autoplay=1&mute=1&controls=0&start=${TRAILER_INTRO_SKIP_SECONDS}` +
      `&playsinline=1&rel=0&modestbranding=1&iv_load_policy=3&disablekb=1&fs=0&enablejsapi=1`
    : null;

  useEffect(() => {
    const timer = window.setTimeout(() => setDwellElapsed(true), HERO_FANART_DWELL_MS);
    return () => window.clearTimeout(timer);
  }, []);

  useEffect(() => {
    if (reducedMotion || !youtubeTrailerKey) return;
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
  }, [reducedMotion, youtubeTrailerKey]);

  useEffect(() => {
    function onFullscreenChange() {
      setIsFullscreen(document.fullscreenElement === heroRef.current);
    }
    document.addEventListener("fullscreenchange", onFullscreenChange);
    return () => {
      document.removeEventListener("fullscreenchange", onFullscreenChange);
      if (quietTimer.current !== null) window.clearTimeout(quietTimer.current);
    };
  }, []);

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

  function computeCastFade(el: HTMLDivElement): { left: number; right: number } {
    const maxScroll = el.scrollWidth - el.clientWidth;
    if (maxScroll <= 1) return { left: 0, right: 0 };
    const FADE_RANGE_PX = 56;
    return {
      left: Math.min(1, Math.max(0, el.scrollLeft / FADE_RANGE_PX)),
      right: Math.min(1, Math.max(0, (maxScroll - el.scrollLeft) / FADE_RANGE_PX)),
    };
  }

  const castCount = enrichmentQuery.data?.cast.length ?? 0;

  useEffect(() => {
    function updateCastFade() {
      const el = castRailRef.current;
      if (!el) return;
      const next = computeCastFade(el);
      setCastFade((prev) =>
        Math.abs(prev.left - next.left) < 0.01 && Math.abs(prev.right - next.right) < 0.01
          ? prev
          : next,
      );
    }
    updateCastFade();
    const el = castRailRef.current;
    if (!el) return;
    const observer = new ResizeObserver(updateCastFade);
    observer.observe(el);
    return () => observer.disconnect();
  }, [castCount]);

  function handleCastScroll() {
    const el = castRailRef.current;
    if (!el) return;
    const next = computeCastFade(el);
    setCastFade((prev) =>
      Math.abs(prev.left - next.left) < 0.01 && Math.abs(prev.right - next.right) < 0.01
        ? prev
        : next,
    );
  }

  function wakeHeroChrome() {
    setHeroActive(true);
    if (quietTimer.current !== null) window.clearTimeout(quietTimer.current);
    quietTimer.current = window.setTimeout(() => setHeroActive(false), 2_200);
  }

  function handleToggleFullscreen() {
    const el = heroRef.current;
    if (!el) return;
    if (document.fullscreenElement === el) {
      feedback(sound, "close");
      void document.exitFullscreen().catch(() => {});
    } else if (el.requestFullscreen) {
      feedback(sound, "open");
      void el.requestFullscreen().catch(() => {});
    }
  }

  function handleToggleMute() {
    const next = !muted;
    setMuted(next);
    iframeRef.current?.contentWindow?.postMessage(
      JSON.stringify({ event: "command", func: next ? "mute" : "unMute", args: [] }),
      "*",
    );
  }

  function handlePlayCopy(entry: MediaEntry) {
    feedback(sound, "play");
    setWatchError(null);
    setPendingAction({ entryId: entry.id, mode: "play" });
    playback.mutate(
      { data: { entryId: entry.id, intent: "PLAY" } },
      {
        onSuccess: (result) => {
          void launchInPlayer(player, result.streamUrl)
            .then((outcome) => {
              if (outcome === "copied") {
                markCopied(entry.id);
              }
            })
            .catch(() => {});
        },
        onSettled: () => setPendingAction(null),
      },
    );
  }

  function handleCopyLink(entry: MediaEntry) {
    feedback(sound, "open");
    setWatchError(null);
    setPendingAction({ entryId: entry.id, mode: "copy" });
    playback.mutate(
      { data: { entryId: entry.id, intent: "COPY" } },
      {
        onSuccess: (result) => {
          void navigator.clipboard
            .writeText(result.streamUrl)
            .then(() => markCopied(entry.id))
            .catch(() => {});
        },
        onSettled: () => setPendingAction(null),
      },
    );
  }

  function handleWatchStatusError(err: unknown) {
    setWatchError((prev) => ({ error: err, count: (prev?.count ?? 0) + 1 }));
  }

  if (mediaQuery.isPending) {
    return <GateStatus loading label="Loading title" />;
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

  return (
    <div className="vault-app relative min-h-dvh bg-[#08080a] text-white/90">
      {/* Sticky Dock — Back + Tabs on left, scroll-revealed centered title, standard right controls */}
      <header className="vault-dock">
        <div className="vault-dock-inner relative">
          <div className="flex items-center gap-2">
            <button
              type="button"
              className="dock-icon-btn cursor-pointer"
              aria-label="Back"
              title="Back"
              onClick={() => {
                feedback(sound, "close");
                const isExternalReferrer =
                  Boolean(document.referrer) &&
                  !document.referrer.startsWith(window.location.origin);
                if (window.history.length > 1 && !isExternalReferrer) {
                  router.back();
                } else {
                  router.push("/library");
                }
              }}
            >
              <ArrowLeft size={14} />
            </button>
            <VaultTabs />
          </div>

          <button
            type="button"
            tabIndex={scrolledPastHero ? 0 : -1}
            aria-hidden={!scrolledPastHero}
            onClick={() => window.scrollTo({ top: 0, behavior: "smooth" })}
            title="Scroll to top"
            className={`pointer-events-auto absolute left-1/2 max-w-[40vw] -translate-x-1/2 cursor-pointer truncate text-[13px] font-medium tracking-[-0.01em] text-white/88 transition duration-200 hover:text-white ${
              scrolledPastHero
                ? "translate-y-0 opacity-100"
                : "pointer-events-none translate-y-1 opacity-0"
            }`}
          >
            {movie.title}
          </button>

          <div className="flex items-center gap-2">
            <div
              aria-hidden={!scrolledPastHero}
              className={`flex items-center gap-1.5 transition duration-200 ${
                scrolledPastHero
                  ? "translate-y-0 opacity-100"
                  : "pointer-events-none translate-y-1 opacity-0"
              }`}
            >
              <WatchStatusToggles
                mediaId={movie.id}
                status={movie.watchStatus}
                sound={sound}
                variant="dock"
                tabIndex={scrolledPastHero ? 0 : -1}
                onError={handleWatchStatusError}
              />
              <span className="mx-0.5 h-4 w-px bg-white/[0.08]" aria-hidden="true" />
            </div>
            <DockRightControls />
          </div>
        </div>
      </header>

      <main className="flex-1 pb-12">
        {/* 1. FULL-BLEED HERO (56vh) — Cross-faded ambient looping trailer over LCP fanart */}
        <section className="relative w-full overflow-hidden">
          <div
            ref={heroRef}
            onPointerMove={wakeHeroChrome}
            onPointerEnter={wakeHeroChrome}
            onPointerLeave={() => {
              if (quietTimer.current !== null) window.clearTimeout(quietTimer.current);
              setHeroActive(false);
            }}
            className="relative h-[56vh] min-h-[400px] max-h-[580px] w-full overflow-hidden bg-black"
          >
            {movie.backdropUrl ? (
              /* eslint-disable-next-line @next/next/no-img-element */
              <img
                src={movie.backdropUrl}
                alt={movie.title}
                width={1920}
                height={1080}
                fetchPriority="high"
                decoding="async"
                className="h-full w-full object-cover object-center"
              />
            ) : (
              <div className="h-full w-full bg-[#0e0e11]" aria-hidden="true" />
            )}

            {!reducedMotion && ambientTrailerSrc && (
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

            {!isFullscreen && (
              <>
                <div className="pointer-events-none absolute inset-0 bg-gradient-to-t from-[#08080a] via-[#08080a]/45 to-black/25" />
                <div className="pointer-events-none absolute inset-0 bg-gradient-to-r from-[#08080a]/80 via-[#08080a]/20 to-transparent" />
              </>
            )}

            {/* Top-Left (Mute) & Top-Right (Fullscreen) — pure symbol chrome */}
            {!reducedMotion && trailerVisible && (
              <div
                className={`pointer-events-none absolute inset-x-0 top-0 z-10 transition-opacity duration-300 ${
                  heroActive ? "opacity-100" : "opacity-0"
                }`}
              >
                <div
                  className={
                    isFullscreen
                      ? "flex w-full items-center justify-between px-5 pt-5"
                      : "mx-auto flex w-full max-w-[1400px] items-center justify-between px-6 pt-5 sm:px-10"
                  }
                >
                  <button
                    type="button"
                    aria-pressed={!muted}
                    aria-label={muted ? "Unmute trailer" : "Mute trailer"}
                    title={muted ? "Unmute trailer" : "Mute trailer"}
                    onClick={handleToggleMute}
                    className="pointer-events-auto grid h-9 w-9 cursor-pointer place-items-center rounded-full bg-transparent text-white/75 transition hover:bg-white/[0.14] hover:text-white active:scale-[0.94]"
                  >
                    {muted ? <VolumeX size={17} /> : <Volume2 size={17} />}
                  </button>

                  <button
                    type="button"
                    aria-label={isFullscreen ? "Exit fullscreen" : "Fullscreen trailer"}
                    title={isFullscreen ? "Exit fullscreen" : "Fullscreen trailer"}
                    onClick={handleToggleFullscreen}
                    className="pointer-events-auto grid h-9 w-9 cursor-pointer place-items-center rounded-full bg-transparent text-white/75 transition hover:bg-white/[0.14] hover:text-white active:scale-[0.94]"
                  >
                    {isFullscreen ? <Minimize2 size={16} /> : <Maximize2 size={16} />}
                  </button>
                </div>
              </div>
            )}

            <div
              ref={heroBottomRef}
              className={`absolute inset-x-0 bottom-0 z-10 ${isFullscreen ? "hidden" : ""}`}
            >
              <div className="mx-auto flex w-full max-w-[1400px] items-end justify-between gap-6 px-6 pb-8 sm:px-10">
                <div className="flex min-w-0 flex-col gap-3">
                  {movie.logoUrl ? (
                    /* eslint-disable-next-line @next/next/no-img-element */
                    <img
                      src={movie.logoUrl}
                      alt={movie.title}
                      width={420}
                      height={140}
                      fetchPriority="high"
                      style={{
                        filter:
                          "brightness(1.28) contrast(1.08) saturate(1.12) drop-shadow(0 8px 26px rgba(0,0,0,0.9)) drop-shadow(0 0 14px rgba(255,255,255,0.05))",
                      }}
                      className="max-h-24 w-auto max-w-[300px] object-contain object-left sm:max-h-28 sm:max-w-[400px]"
                    />
                  ) : (
                    <h1 className="text-3xl font-semibold tracking-[-0.025em] text-white sm:text-5xl">
                      {movie.title}
                    </h1>
                  )}

                  <div className="flex flex-wrap items-center gap-x-2 gap-y-1.5 text-[13px] tracking-[-0.005em] text-white/65">
                    {displayYear && (
                      <span className="font-medium text-white/90">{displayYear}</span>
                    )}
                    {movie.certification && (
                      <>
                        {displayYear && <span className="text-white/25">·</span>}
                        <span className="rounded-full border border-white/15 px-2 py-0.5 text-[10px] font-medium tracking-wider text-white/75">
                          {movie.certification}
                        </span>
                      </>
                    )}
                    {movie.runtimeMinutes && (
                      <>
                        {(displayYear || movie.certification) && (
                          <span className="text-white/25">·</span>
                        )}
                        <span>{formatRuntime(movie.runtimeMinutes)}</span>
                      </>
                    )}
                    {movie.genres.length > 0 && (
                      <>
                        {(displayYear || movie.certification || movie.runtimeMinutes) && (
                          <span className="text-white/25">·</span>
                        )}
                        <span>{movie.genres.join(" · ")}</span>
                      </>
                    )}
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
        </section>

        {/* BELOW THE FOLD — Copies (+ prominent DMM action) → Synopsis + Director → Cast → More Like This → External Logos */}
        <div className="mx-auto flex w-full max-w-[1400px] flex-col gap-12 px-6 pt-4 sm:px-10">
          {/* 2. PLAYABLE COPIES + ZERO-WORD DMM PILL */}
          {(movie.entries.length > 0 || imdbId) && (
            <section aria-label="Copies" className="flex max-w-[660px] flex-col gap-2.5">
              {movie.entries.map((entry) => {
                const badges = extractReleaseBadges(entry.name);
                const account = debridAccounts.find((a) => a.id === entry.connectionId);
                const isOpening =
                  playback.isPending &&
                  pendingAction?.entryId === entry.id &&
                  pendingAction.mode === "play";
                const isCopying =
                  playback.isPending &&
                  pendingAction?.entryId === entry.id &&
                  pendingAction.mode === "copy";
                const copied = copiedKey === entry.id;
                const hasSpecs = Boolean(entry.videoResolution) || badges.length > 0;
                const tooltip = account ? `${entry.name} · ${account.accountName}` : entry.name;

                return (
                  <div
                    key={entry.id}
                    className="group flex items-center justify-between gap-4 rounded-xl border border-white/[0.06] bg-transparent px-2.5 py-2 transition hover:border-white/[0.15] hover:bg-white/[0.045]"
                  >
                    <button
                      type="button"
                      disabled={playback.isPending}
                      onClick={() => handlePlayCopy(entry)}
                      title={tooltip}
                      aria-label={`Play ${tooltip}`}
                      className="flex min-w-0 flex-1 cursor-pointer items-center gap-3 text-left disabled:opacity-60"
                    >
                      <span className="grid h-8 w-8 shrink-0 place-items-center rounded-full bg-white/[0.09] text-white/85 transition group-hover:scale-[1.04] group-hover:bg-white group-hover:text-zinc-950">
                        {isOpening ? (
                          <span className="text-[11px] font-medium">…</span>
                        ) : (
                          <Play size={12} fill="currentColor" className="translate-x-[1px]" />
                        )}
                      </span>

                      <div className="flex min-w-0 flex-1 items-center">
                        {hasSpecs ? (
                          <ReleaseSpecGlyphs resolution={entry.videoResolution} badges={badges} />
                        ) : (
                          <span className="truncate text-[13px] text-white/55 transition group-hover:text-white/80">
                            {entry.name}
                          </span>
                        )}
                      </div>

                      <div className="flex shrink-0 items-center gap-2.5">
                        {account && (
                          <span
                            title={`${account.providerLabel} · ${account.accountName}`}
                            className="inline-flex opacity-70 transition group-hover:opacity-95"
                          >
                            <ProviderLogo
                              logoUrl={account.logoUrl}
                              label={account.providerLabel}
                              size={14}
                            />
                          </span>
                        )}
                        <span className="w-[62px] text-right text-[12px] tabular-nums text-white/58">
                          {entry.sizeBytes > 0 ? formatBytes(entry.sizeBytes) : ""}
                        </span>
                      </div>
                    </button>

                    <button
                      type="button"
                      disabled={playback.isPending}
                      aria-label="Copy stream URL"
                      title="Copy stream URL"
                      onClick={() => handleCopyLink(entry)}
                      className="grid h-8 w-8 shrink-0 cursor-pointer place-items-center rounded-full text-white/30 transition hover:bg-white/[0.1] hover:text-white/90 group-hover:text-white/55 active:scale-[0.94] disabled:opacity-50"
                    >
                      {isCopying ? (
                        <span className="text-[11px]">…</span>
                      ) : copied ? (
                        <Check size={13} />
                      ) : (
                        <Copy size={13} />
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
                    className="group inline-flex h-9 items-center gap-2 rounded-full border border-white/[0.10] bg-white/[0.03] px-3.5 no-underline transition hover:border-white/[0.24] hover:bg-white/[0.08]"
                  >
                    {/* eslint-disable-next-line @next/next/no-img-element */}
                    <img
                      src="/logos/dmm.svg"
                      alt="DMM"
                      width={15}
                      height={15}
                      className="opacity-80 transition group-hover:opacity-100"
                    />
                    <ArrowUpRight
                      size={13}
                      className="text-white/40 transition group-hover:translate-x-[1px] group-hover:-translate-y-[1px] group-hover:text-white/90"
                    />
                  </a>
                </div>
              )}
            </section>
          )}

          {/* 3. SYNOPSIS + DIRECTOR */}
          {(movie.overview || movie.director) && (
            <section className="max-w-[660px]">
              {movie.overview && (
                <p className="text-[15px] leading-[1.7] text-white/72">{movie.overview}</p>
              )}
              {movie.director && (
                <p className="mt-3 text-[13px] text-white/40">
                  Directed by <span className="font-medium text-white/80">{movie.director}</span>
                </p>
              )}
            </section>
          )}

          {/* 4. CAST RAIL — continuous scroll-linked edge fades */}
          {cast.length > 0 && (
            <section aria-labelledby="cast-heading">
              <h2
                id="cast-heading"
                className="mb-4 text-[15px] font-medium tracking-[-0.015em] text-white/88"
              >
                Cast
              </h2>

              <div className="relative">
                <div
                  ref={castRailRef}
                  onScroll={handleCastScroll}
                  className="flex snap-x snap-proximity gap-4 overflow-x-auto overscroll-x-contain scroll-smooth pb-2 [scrollbar-width:none]"
                >
                  {cast.map((person) => (
                    <div key={person.id} className="w-[118px] shrink-0 snap-start">
                      <div className="aspect-[3/4] w-full overflow-hidden rounded-lg border border-white/[0.06] bg-[#141417]">
                        {person.profileUrl ? (
                          /* eslint-disable-next-line @next/next/no-img-element */
                          <img
                            src={person.profileUrl}
                            alt={person.name}
                            width={200}
                            height={267}
                            loading="lazy"
                            decoding="async"
                            className="h-full w-full object-cover object-top"
                          />
                        ) : (
                          <div className="grid h-full w-full place-items-center text-lg font-medium text-white/25">
                            {person.name.slice(0, 1)}
                          </div>
                        )}
                      </div>
                      <p className="mt-2 truncate text-[12px] font-medium text-white/85">
                        {person.name}
                      </p>
                      {person.character && (
                        <p className="truncate text-[11px] text-white/40">{person.character}</p>
                      )}
                    </div>
                  ))}
                </div>

                <div
                  aria-hidden="true"
                  style={{ opacity: castFade.left }}
                  className="pointer-events-none absolute inset-y-0 left-0 w-16 bg-gradient-to-r from-[#08080a] via-[#08080a]/65 to-transparent transition-opacity duration-150 ease-out"
                />
                <div
                  aria-hidden="true"
                  style={{ opacity: castFade.right }}
                  className="pointer-events-none absolute inset-y-0 right-0 w-16 bg-gradient-to-l from-[#08080a] via-[#08080a]/65 to-transparent transition-opacity duration-150 ease-out"
                />
              </div>
            </section>
          )}

          {/* 5. RECOMMENDED & SIMILAR — pure fanart + logo cards */}
          <RelatedMoviesSection
            id="recommended-heading"
            heading="Recommended"
            items={recommendations}
            sound={sound}
          />
          <RelatedMoviesSection
            id="similar-heading"
            heading="Similar"
            items={similar}
            sound={sound}
          />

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
                  className="inline-flex h-8 items-center gap-1.5 rounded-full border border-white/[0.09] bg-white/[0.04] px-3 opacity-70 no-underline transition hover:border-white/20 hover:bg-white/[0.1] hover:opacity-100"
                >
                  {/* eslint-disable-next-line @next/next/no-img-element */}
                  <img src="/api/providers/simkl/logo" alt="Simkl" width={14} height={14} />
                  <ArrowUpRight size={12} className="text-white/45" />
                </a>
              )}
              {imdbId && (
                <a
                  href={`https://www.imdb.com/title/${imdbId}/`}
                  target="_blank"
                  rel="noreferrer"
                  aria-label={`View ${movie.title} on IMDb`}
                  title="View on IMDb"
                  className="inline-flex h-8 items-center gap-1.5 rounded-full border border-white/[0.09] bg-white/[0.04] px-2.5 opacity-70 no-underline transition hover:border-white/20 hover:bg-white/[0.1] hover:opacity-100"
                >
                  <ImdbBadge />
                  <ArrowUpRight size={12} className="text-white/45" />
                </a>
              )}
              {tmdbId && (
                <a
                  href={`https://www.themoviedb.org/movie/${tmdbId}`}
                  target="_blank"
                  rel="noreferrer"
                  aria-label={`View ${movie.title} on TMDB`}
                  title="View on TMDB"
                  className="inline-flex h-8 items-center gap-1.5 rounded-full border border-white/[0.09] bg-white/[0.04] px-2.5 opacity-70 no-underline transition hover:border-white/20 hover:bg-white/[0.1] hover:opacity-100"
                >
                  <TmdbBadge />
                  <ArrowUpRight size={12} className="text-white/45" />
                </a>
              )}
            </footer>
          )}
        </div>
      </main>

      <ErrorToast
        message={visibleMessage}
        diagnostics={
          visibleMessage && !needsSimklAccounts ? formatErrorDiagnostics(activeError) : null
        }
        actionLabel={needsSimklAccounts ? "Accounts" : undefined}
        onRetry={needsSimklAccounts ? () => router.push("/accounts") : undefined}
        onDismiss={() => {
          setWatchError(null);
          dismiss();
        }}
      />
    </div>
  );
}
