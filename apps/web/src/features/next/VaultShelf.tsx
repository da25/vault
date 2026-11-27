"use client";

import "./styles/vault.css";
import { useCallback, useDeferredValue, useEffect, useMemo, useRef, useState } from "react";
import Link from "next/link";
import { AnimatePresence, motion, MotionConfig } from "motion/react";
import { Select } from "@base-ui/react/select";
import { useQuery } from "@tanstack/react-query";
import { Check, ChevronDown, Copy, ExternalLink, Play, Search, Sparkles, X } from "lucide-react";
import { api, unwrap } from "@/lib/client";
import { ConfirmDialog } from "./components/ConfirmDialog";
import { ConnectGate, type DevicePrompt } from "./components/ConnectGate";
import { ErrorToast } from "./components/ErrorToast";
import { MediaCard } from "./components/MediaCard";
import { SignInGate } from "./components/SignInGate";
import { MORPH_SPRING, TrailerStage } from "./components/TrailerStage";
import {
  DockRightControls,
  PreviewStateBar,
  TopBarSyncControl,
  type ConnectedAccount,
  type MockSyncPhase,
  type PreviewView,
} from "./components/VaultDock";
import { formatGb, MOCK_MOVIES, PLAYER_OPTIONS, type MockVersion, type VaultMovie } from "./data/mockCatalog";
import { feedback, warmFeedback } from "./lib/feedback";

const DEFAULT_PLAYER = PLAYER_OPTIONS[0];

interface LaunchEvent {
  movieTitle: string;
  version: MockVersion;
  fileName?: string;
  playerLabel: string;
  launchUrl: string;
}

function fiveVersions(movie: VaultMovie): MockVersion[] {
  const pool = [...movie.versions];
  let idx = 1;
  while (pool.length < 5) {
    pool.push({
      id: `${movie.id}-synth-${idx}`,
      resolution: idx % 2 === 0 ? "1080p" : "4K",
      sizeGb: idx % 2 === 0 ? 11.2 : 31.6,
      hdr: idx % 2 === 0 ? undefined : "Dolby Vision",
      audio: idx % 2 === 0 ? "DD+ 5.1" : "Atmos",
      source: idx % 2 === 0 ? "WEB-DL" : "BluRay",
      provider: idx % 3 === 0 ? "TorBox" : "AllDebrid",
      folderName: `${movie.title.replace(/\s+/g, ".")}.${movie.year}.${idx % 2 === 0 ? "1080p" : "2160p"}-GRP${idx}`,
    });
    idx++;
  }
  return pool.slice(0, 5).sort((a, b) => b.sizeGb - a.sizeGb);
}

const INITIAL_MOCK_ACCOUNTS: ConnectedAccount[] = [
  { id: "rd-1", providerLabel: "Real-Debrid", badge: "RD", accountName: "dost_rd" },
  { id: "rd-2", providerLabel: "Real-Debrid", badge: "RD", accountName: "rd_backup" },
];

export function VaultShelf() {
  const [dataSource, setDataSource] = useState<"live" | "mock">("live");
  const [sort, setSort] = useState<"RECENT" | "TITLE">("RECENT");
  const [search, setSearch] = useState("");
  const deferredSearch = useDeferredValue(search);
  const [searchOpen, setSearchOpen] = useState(false);
  const [openMovieId, setOpenMovieId] = useState<string | null>(null);
  const [lastLaunch, setLastLaunch] = useState<LaunchEvent | null>(null);
  const [copiedUrl, setCopiedUrl] = useState(false);
  const [playerId, setPlayerId] = useState<string>(DEFAULT_PLAYER.id);
  const [sound, setSound] = useState(true);
  const [syncPhase, setSyncPhase] = useState<MockSyncPhase>("idle");
  const [accounts, setAccounts] = useState<ConnectedAccount[]>(INITIAL_MOCK_ACCOUNTS);
  const [pendingDisconnect, setPendingDisconnect] = useState<ConnectedAccount | null>(null);
  const [previewView, setPreviewView] = useState<PreviewView>("shelf");
  const [mockDevice, setMockDevice] = useState<DevicePrompt | undefined>(undefined);
  const [toastMessage, setToastMessage] = useState<string | null>(null);

  const trailerPositions = useRef(new Map<string, number>());
  const shelfRef = useRef<HTMLElement>(null);
  const cardRefs = useRef(new Map<string, HTMLButtonElement | null>());
  const searchRef = useRef<HTMLInputElement>(null);

  // Pre-decode soundcn buffers once on first user interaction.
  useEffect(() => {
    const warm = () => warmFeedback();
    window.addEventListener("pointerdown", warm, { once: true, passive: true });
    return () => window.removeEventListener("pointerdown", warm);
  }, []);

  const liveMedia = useQuery({
    queryKey: ["next-live-media"],
    enabled: dataSource === "live",
    staleTime: 5 * 60_000,
    refetchOnWindowFocus: false,
    retry: false,
    queryFn: async ({ signal }) =>
      unwrap(await api.GET("/api/media", { params: { query: { type: "movie", sort: "RECENT", limit: 30 } }, signal })),
  });

  const usingLive = dataSource === "live" && Boolean(liveMedia.data?.items.length);

  const movies: VaultMovie[] = useMemo(() => {
    if (usingLive && liveMedia.data?.items.length) {
      return liveMedia.data.items.map((item, idx) => ({
        id: item.id,
        title: item.title,
        year: 2024,
        runtime: "",
        rating: "",
        genres: [],
        synopsis: "",
        youtubeTrailerKey: item.youtubeTrailerKey ?? undefined,
        backdropUrl: item.backdropUrl ?? undefined,
        accentFrom: MOCK_MOVIES[idx % MOCK_MOVIES.length].accentFrom,
        accentTo: MOCK_MOVIES[idx % MOCK_MOVIES.length].accentTo,
        versions: MOCK_MOVIES[idx % MOCK_MOVIES.length].versions,
      }));
    }
    return MOCK_MOVIES;
  }, [usingLive, liveMedia.data]);

  const visibleMovies = useMemo(() => {
    const q = deferredSearch.trim().toLowerCase();
    const filtered = q ? movies.filter((m) => m.title.toLowerCase().includes(q)) : movies;
    return sort === "TITLE" ? [...filtered].sort((a, b) => a.title.localeCompare(b.title)) : filtered;
  }, [movies, deferredSearch, sort]);

  const openMovie = useCallback(
    (nextId: string) => {
      feedback(sound, "open");
      setOpenMovieId(nextId);
    },
    [sound],
  );

  const closePreview = useCallback(() => {
    setOpenMovieId((prevId) => {
      if (!prevId) return null;
      feedback(sound, "close");
      cardRefs.current.get(prevId)?.focus({ preventScroll: true });
      return null;
    });
  }, [sound]);

  // Keep latest navigation state in a ref so the global keydown listener binds once.
  const navRef = useRef({ openMovieId, visibleMovies, sound });
  useEffect(() => {
    navRef.current = { openMovieId, visibleMovies, sound };
  }, [openMovieId, visibleMovies, sound]);

  useEffect(() => {
    function onKeyDown(event: KeyboardEvent) {
      const target = event.target;
      const inField = target instanceof HTMLElement && Boolean(target.closest("input, textarea, select, [contenteditable]"));
      if (event.key === "/" && !event.metaKey && !event.ctrlKey && !event.altKey && !inField) {
        event.preventDefault();
        feedback(navRef.current.sound, "open");
        setSearchOpen(true);
        requestAnimationFrame(() => searchRef.current?.focus());
        return;
      }
      const { openMovieId: activeId, visibleMovies: list } = navRef.current;
      if (!activeId || inField) return;
      if (event.key === "Escape") {
        if (document.fullscreenElement) return;
        event.preventDefault();
        closePreview();
        return;
      }
      const idx = list.findIndex((m) => m.id === activeId);
      if (idx < 0) return;
      const step =
        event.key === "ArrowRight"
          ? 1
          : event.key === "ArrowLeft"
            ? -1
            : event.key === "ArrowDown"
              ? 3
              : event.key === "ArrowUp"
                ? -3
                : 0;
      if (step !== 0) {
        const next = list[idx + step];
        if (next) {
          event.preventDefault();
          openMovie(next.id);
          cardRefs.current.get(next.id)?.scrollIntoView({ behavior: "smooth", block: "nearest" });
        }
      }
    }
    window.addEventListener("keydown", onKeyDown);
    return () => window.removeEventListener("keydown", onKeyDown);
  }, [closePreview, openMovie]);

  // Click anywhere outside the open stage, cards, dropdown, or top dock to close.
  useEffect(() => {
    if (!openMovieId) return;
    function onPointerDown(event: PointerEvent) {
      if (event.button !== 0) return;
      const target = event.target;
      if (!(target instanceof Element)) return;
      if (target.closest(".cinema-stage-wrap, .cinema-card, .vault-select-popup, .vault-dock, .next-sheet-popup, .next-variant-bar")) {
        return;
      }
      closePreview();
    }
    document.addEventListener("pointerdown", onPointerDown);
    return () => document.removeEventListener("pointerdown", onPointerDown);
  }, [openMovieId, closePreview]);

  const registerCardRef = useCallback((id: string, el: HTMLButtonElement | null) => {
    if (el) {
      cardRefs.current.set(id, el);
    } else {
      cardRefs.current.delete(id);
    }
  }, []);

  const handleToggleOpen = useCallback(
    (id: string, currentlyOpen: boolean) => {
      if (currentlyOpen) {
        closePreview();
      } else {
        openMovie(id);
      }
    },
    [closePreview, openMovie],
  );

  const handleLaunch = useCallback((movie: VaultMovie, version: MockVersion, fileName?: string) => {
    const syntheticStream = `http://127.0.0.1:8080/api/playback/streams/demo-${version.id}`;
    setLastLaunch({
      movieTitle: movie.title,
      version,
      fileName,
      playerLabel: DEFAULT_PLAYER.label,
      launchUrl: DEFAULT_PLAYER.buildUrl(syntheticStream),
    });
    setCopiedUrl(false);
  }, []);

  const activeMovie = useMemo(
    () => (openMovieId ? visibleMovies.find((m) => m.id === openMovieId) ?? null : null),
    [openMovieId, visibleMovies],
  );
  const activeVersions = useMemo(() => (activeMovie ? fiveVersions(activeMovie) : []), [activeMovie]);
  const searchExpanded = searchOpen || search.length > 0;

  return (
    <MotionConfig reducedMotion="user">
      <div className="next-vault">
        {previewView === "signin" ? (
          <SignInGate onDemoSignIn={() => setPreviewView("shelf")} />
        ) : previewView === "connect" ? (
          <ConnectGate
            sound={sound}
            device={mockDevice}
            onStart={() =>
              setMockDevice({
                providerLabel: "Real-Debrid",
                userCode: "VLT8-4K9Q",
                verificationUrl: "https://real-debrid.com/device",
              })
            }
            onCancel={() => setMockDevice(undefined)}
            onBack={() => {
              setMockDevice(undefined);
              setPreviewView("shelf");
            }}
          />
        ) : (
          <>
            <header className="vault-dock">
          <div className="vault-dock-inner">
            <Select.Root
              value={sort}
              onValueChange={(value) => {
                feedback(sound, "open");
                setOpenMovieId(null);
                setSort(value === "TITLE" ? "TITLE" : "RECENT");
              }}
            >
              <Select.Trigger className="vault-select-trigger" aria-label="Sort media">
                <Select.Value>{sort === "TITLE" ? "A–Z" : "Recent"}</Select.Value>
                <Select.Icon className="vault-select-icon">
                  <ChevronDown size={13} />
                </Select.Icon>
              </Select.Trigger>
              <Select.Portal>
                <Select.Positioner alignItemWithTrigger={false} side="bottom" align="start" sideOffset={6} className="z-50">
                  <Select.Popup className="vault-select-popup">
                    <Select.List className="flex flex-col gap-0.5">
                      <Select.Item value="RECENT" className="vault-select-item">
                        <Select.ItemText>Recent</Select.ItemText>
                        <Select.ItemIndicator>
                          <Check size={13} />
                        </Select.ItemIndicator>
                      </Select.Item>
                      <Select.Item value="TITLE" className="vault-select-item">
                        <Select.ItemText>A–Z</Select.ItemText>
                        <Select.ItemIndicator>
                          <Check size={13} />
                        </Select.ItemIndicator>
                      </Select.Item>
                    </Select.List>
                  </Select.Popup>
                </Select.Positioner>
              </Select.Portal>
            </Select.Root>

            <div className="flex items-center gap-2">
              <div
                className="vault-search-pill"
                data-expanded={searchExpanded || undefined}
                onBlur={(e) => {
                  if (!e.currentTarget.contains(e.relatedTarget) && search.trim() === "") {
                    setSearchOpen(false);
                  }
                }}
              >
                <button
                  type="button"
                  className="vault-search-toggle"
                  aria-label="Search media"
                  title="Search (/)"
                  onClick={() => {
                    if (!searchExpanded) feedback(sound, "open");
                    setSearchOpen(true);
                    requestAnimationFrame(() => searchRef.current?.focus());
                  }}
                >
                  <Search size={14} aria-hidden="true" />
                </button>
                <input
                  ref={searchRef}
                  type="search"
                  value={search}
                  tabIndex={searchExpanded ? 0 : -1}
                  onFocus={() => setSearchOpen(true)}
                  onKeyDown={(e) => {
                    if (e.key === "Escape") {
                      e.preventDefault();
                      feedback(sound, "close");
                      setSearch("");
                      setSearchOpen(false);
                      searchRef.current?.blur();
                    }
                  }}
                  onChange={(e) => {
                    setOpenMovieId(null);
                    setSearch(e.target.value);
                  }}
                  placeholder="Search"
                  aria-label="Search media"
                  className="vault-search-input"
                />
                {search.length > 0 && (
                  <button
                    type="button"
                    className="vault-search-clear"
                    aria-label="Clear search"
                    onMouseDown={(e) => e.preventDefault()}
                    onClick={() => {
                      feedback(sound, "close");
                      setSearch("");
                      searchRef.current?.focus();
                    }}
                  >
                    <X size={12} aria-hidden="true" />
                  </button>
                )}
              </div>

              <TopBarSyncControl
                syncPhase={syncPhase}
                sound={sound}
                onSyncTrigger={() => setSyncPhase("syncing")}
                onSyncStop={() => setSyncPhase("idle")}
                onPullNew={() => setSyncPhase("idle")}
              />

              <DockRightControls
                player={playerId}
                onPlayerChange={setPlayerId}
                sound={sound}
                onSoundToggle={() => setSound((s) => !s)}
                accounts={accounts}
                onRequestDisconnect={setPendingDisconnect}
                onAddAccount={() => {
                  setAccounts((prev) => [
                    ...prev,
                    {
                      id: `rd-${Date.now()}`,
                      providerLabel: "Real-Debrid",
                      badge: "RD",
                      accountName: `rd_account_${prev.length + 1}`,
                    },
                  ]);
                }}
              />

              <button
                type="button"
                className="dock-icon-btn"
                aria-pressed={usingLive}
                aria-label="Toggle live library or mock titles"
                title={usingLive ? "Using live Vault library (click for mock titles)" : "Using mock titles (click for live library)"}
                onClick={() => {
                  feedback(sound, "open");
                  setOpenMovieId(null);
                  setDataSource((d) => (d === "live" ? "mock" : "live"));
                }}
              >
                <Sparkles size={14} />
              </button>

              <Link
                href="/"
                title="Open main Vault app"
                className="inline-flex h-[30px] items-center rounded-lg border border-white/10 bg-white/[0.04] px-2.5 text-xs font-medium text-zinc-300 transition hover:bg-white/10 hover:text-white"
              >
                App →
              </Link>
            </div>
          </div>
        </header>

            {previewView === "empty" ? (
              <main className="next-empty-state">
                <p className="next-empty-copy">Your library is empty.</p>
                <button
                  type="button"
                  className="sym-play-primary"
                  onClick={() => {
                    feedback(sound, "open");
                    setSyncPhase("syncing");
                    setPreviewView("shelf");
                  }}
                >
                  Sync library
                </button>
              </main>
            ) : previewView === "no-match" || (previewView === "shelf" && visibleMovies.length === 0) ? (
              <main className="next-empty-state">
                <p className="next-empty-copy">No matching titles.</p>
                <button
                  type="button"
                  className="sym-pill"
                  onClick={() => {
                    feedback(sound, "close");
                    setSearch("");
                    setSearchOpen(false);
                    setPreviewView("shelf");
                  }}
                >
                  Clear search
                </button>
              </main>
            ) : (
              <main ref={shelfRef} className="cinema-shelf" data-has-open={openMovieId ? "true" : undefined}>
                {previewView === "loading"
                  ? Array.from({ length: 6 }, (_, i) => (
                    <div key={i} className="next-skeleton-card" aria-hidden="true" />
                  ))
                  : visibleMovies.map((movie, index) => (
                    <MediaCard
                      key={movie.id}
                      movie={movie}
                      eager={index < 6}
                      priority={index < 2 ? "high" : undefined}
                      isOpen={openMovieId === movie.id}
                      registerRef={registerCardRef}
                      onToggleOpen={handleToggleOpen}
                    />
                  ))}

                <div className="cinema-sticky-layer">
                  <AnimatePresence>
                    {activeMovie && previewView === "shelf" && (
                      <TrailerStage
                        key={activeMovie.id}
                        movie={activeMovie}
                        versions={activeVersions}
                        sound={sound}
                        shelfRef={shelfRef}
                        cardRefs={cardRefs}
                        trailerPositions={trailerPositions}
                        onLaunch={handleLaunch}
                        onClose={closePreview}
                      />
                    )}
                  </AnimatePresence>
                </div>
              </main>
            )}
          </>
        )}

        <AnimatePresence>
          {lastLaunch && (
            <motion.div
              key="launch-toast"
              initial={{ opacity: 0, y: 12, scale: 0.96 }}
              animate={{ opacity: 1, y: 0, scale: 1 }}
              exit={{ opacity: 0, y: 8, scale: 0.96 }}
              transition={MORPH_SPRING}
              role="status"
              className="fixed bottom-5 right-5 z-50 flex items-center gap-3 rounded-full border border-white/15 bg-zinc-900/95 py-2 pl-4 pr-2.5 shadow-2xl backdrop-blur-xl"
            >
              <Play size={13} fill="currentColor" className="text-white" aria-hidden="true" />
              <span className="text-xs font-medium text-white">
                {lastLaunch.playerLabel} · {lastLaunch.version.resolution} · {formatGb(lastLaunch.version.sizeGb)}
              </span>
              <a
                href={lastLaunch.launchUrl}
                className="inline-flex h-7 items-center gap-1 rounded-full bg-white px-3 text-[11.5px] font-semibold text-black hover:bg-zinc-200"
              >
                <ExternalLink size={11} />
              </a>
              <button
                type="button"
                aria-label="Copy launch URL"
                onClick={() => {
                  void navigator.clipboard?.writeText(lastLaunch.launchUrl);
                  setCopiedUrl(true);
                }}
                className="grid h-7 w-7 place-items-center rounded-full bg-white/8 text-zinc-200 hover:bg-white/15"
              >
                {copiedUrl ? <Check size={12} /> : <Copy size={12} />}
              </button>
              <button
                type="button"
                aria-label="Dismiss"
                onClick={() => setLastLaunch(null)}
                className="grid h-7 w-7 place-items-center rounded-full text-zinc-400 hover:bg-white/10 hover:text-white"
              >
                <X size={12} />
              </button>
            </motion.div>
          )}
        </AnimatePresence>
        <ConfirmDialog
          open={pendingDisconnect !== null}
          title={pendingDisconnect ? `Disconnect ${pendingDisconnect.accountName}?` : "Disconnect account?"}
          description="Titles linked only to this account will be removed from your shelf."
          confirmLabel="Disconnect"
          onConfirm={() => {
            feedback(sound, "close");
            if (pendingDisconnect) {
              setAccounts((prev) => prev.filter((a) => a.id !== pendingDisconnect.id));
            }
            setPendingDisconnect(null);
          }}
          onCancel={() => {
            feedback(sound, "close");
            setPendingDisconnect(null);
          }}
        />

        <ErrorToast
          message={toastMessage}
          onRetry={() => {
            feedback(sound, "open");
            setToastMessage(null);
          }}
          onDismiss={() => {
            feedback(sound, "close");
            setToastMessage(null);
          }}
        />

        <PreviewStateBar
          view={previewView}
          onViewChange={(v) => {
            setOpenMovieId(null);
            setPreviewView(v);
          }}
          syncPhase={syncPhase}
          onCycleSync={() =>
            setSyncPhase((p) => (p === "idle" ? "syncing" : p === "syncing" ? "ready" : "idle"))
          }
          toastVisible={toastMessage !== null}
          onToggleToast={() =>
            setToastMessage((m) => (m ? null : "Could not reach provider. Try again shortly."))
          }
        />
      </div>
    </MotionConfig>
  );
}
