"use client";

import { useCallback, useDeferredValue, useEffect, useMemo, useRef, useState } from "react";
import Link from "next/link";
import { AnimatePresence, motion } from "motion/react";
import { Select } from "@base-ui/react/select";
import { useInfiniteQuery } from "@tanstack/react-query";
import { Check, ChevronDown, Copy, ExternalLink, Play, Search, X } from "lucide-react";
import { ConfirmDialog } from "./components/ConfirmDialog";
import { ErrorToast } from "./components/ErrorToast";
import { MediaCard } from "./components/MediaCard";
import { MORPH_SPRING, TrailerStage } from "./components/TrailerStage";
import {
  DockRightControls,
  TopBarSyncControl,
  type ConnectedAccount,
  type MockSyncPhase,
} from "./components/VaultDock";
import { formatGb, MOCK_MOVIES, PLAYER_OPTIONS, type MockVersion } from "./data/mockCatalog";
import { feedback } from "./lib/feedback";
import { readSavedPlayer, savePlayer, type PlayerId } from "./lib/preferences";
import { mediaListQuery, type AppUser, type Connection, type Media, type MediaSort } from "./lib/queries";

const DEFAULT_PLAYER = PLAYER_OPTIONS[0];

interface LaunchEvent {
  movieTitle: string;
  version: MockVersion;
  fileName?: string;
  playerLabel: string;
  launchUrl: string;
}

function demoVersions(media: Media): MockVersion[] {
  const pool = [...MOCK_MOVIES[0].versions];
  return pool.sort((a, b) => b.sizeGb - a.sizeGb).map((v) => ({ ...v, id: `${media.id}-${v.id}` }));
}

function toConnectedAccount(connection: Connection): ConnectedAccount {
  return {
    id: connection.id,
    providerLabel: connection.provider === "real_debrid" ? "Real-Debrid" : connection.provider,
    badge: connection.provider === "real_debrid" ? "RD" : "DB",
    accountName: connection.externalAccountId || connection.id,
  };
}

export function VaultShelf({
  user,
  connections,
  sound,
  onSoundToggle,
  onAddAccount,
  onDisconnect,
  onSignOut,
  accountError,
}: {
  user: AppUser;
  connections: Connection[];
  sound: boolean;
  onSoundToggle: () => void;
  onAddAccount: () => void;
  onDisconnect: (id: string) => void;
  onSignOut: () => void;
  accountError?: string | null;
}) {
  const [sort, setSort] = useState<MediaSort>("RECENT");
  const [search, setSearch] = useState("");
  const deferredSearch = useDeferredValue(search.trim());
  const [searchOpen, setSearchOpen] = useState(false);
  const [openMediaId, setOpenMediaId] = useState<string | null>(null);
  const [lastLaunch, setLastLaunch] = useState<LaunchEvent | null>(null);
  const [copiedUrl, setCopiedUrl] = useState(false);
  const [playerId, setPlayerId] = useState<PlayerId>(readSavedPlayer);
  const [syncPhase, setSyncPhase] = useState<MockSyncPhase>("idle");
  const [pendingDisconnect, setPendingDisconnect] = useState<ConnectedAccount | null>(null);
  const [dismissedError, setDismissedError] = useState<string | null>(null);

  const accounts = useMemo(() => connections.map(toConnectedAccount), [connections]);
  const userName = user.displayName || user.email;

  const trailerPositions = useRef(new Map<string, number>());
  const shelfRef = useRef<HTMLElement>(null);
  const cardRefs = useRef(new Map<string, HTMLButtonElement | null>());
  const searchRef = useRef<HTMLInputElement>(null);
  const loadMoreSentinel = useRef<HTMLDivElement>(null);

  const mediaQuery = useInfiniteQuery(mediaListQuery(sort, deferredSearch));
  const { hasNextPage, isFetchingNextPage, isFetchNextPageError, fetchNextPage } = mediaQuery;

  useEffect(() => {
    const target = loadMoreSentinel.current;
    if (!target || !hasNextPage) return;
    const observer = new IntersectionObserver(
      (entries) => {
        if (entries[0]?.isIntersecting && !isFetchingNextPage && !isFetchNextPageError) {
          void fetchNextPage();
        }
      },
      { rootMargin: "400px" },
    );
    observer.observe(target);
    return () => observer.disconnect();
  }, [hasNextPage, isFetchingNextPage, isFetchNextPageError, fetchNextPage]);

  const items: Media[] = useMemo(
    () => [
      ...new Map(
        (mediaQuery.data?.pages.flatMap((page) => page.items) ?? []).map((item) => [item.id, item]),
      ).values(),
    ],
    [mediaQuery.data],
  );

  const openMedia = useCallback(
    (nextId: string) => {
      feedback(sound, "open");
      setOpenMediaId(nextId);
    },
    [sound],
  );

  const closePreview = useCallback(() => {
    setOpenMediaId((prevId) => {
      if (!prevId) return null;
      feedback(sound, "close");
      cardRefs.current.get(prevId)?.focus({ preventScroll: true });
      return null;
    });
  }, [sound]);

  // Keep latest navigation state in a ref so the global keydown listener binds once.
  const navRef = useRef({ openMediaId, items, sound });
  useEffect(() => {
    navRef.current = { openMediaId, items, sound };
  }, [openMediaId, items, sound]);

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
      const { openMediaId: activeId, items: list } = navRef.current;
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
          openMedia(next.id);
          cardRefs.current.get(next.id)?.scrollIntoView({ behavior: "smooth", block: "nearest" });
        }
      }
    }
    window.addEventListener("keydown", onKeyDown);
    return () => window.removeEventListener("keydown", onKeyDown);
  }, [closePreview, openMedia]);

  // Click anywhere outside the open stage, cards, dropdown, or top dock to close.
  useEffect(() => {
    if (!openMediaId) return;
    function onPointerDown(event: PointerEvent) {
      if (event.button !== 0) return;
      const target = event.target;
      if (!(target instanceof Element)) return;
      if (target.closest(".cinema-stage-wrap, .cinema-card, .vault-select-popup, .vault-dock, .next-sheet-popup")) {
        return;
      }
      closePreview();
    }
    document.addEventListener("pointerdown", onPointerDown);
    return () => document.removeEventListener("pointerdown", onPointerDown);
  }, [openMediaId, closePreview]);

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
        openMedia(id);
      }
    },
    [closePreview, openMedia],
  );

  const handleLaunch = useCallback((media: Media, version: MockVersion, fileName?: string) => {
    const syntheticStream = `http://127.0.0.1:8080/api/playback/streams/demo-${version.id}`;
    setLastLaunch({
      movieTitle: media.title,
      version,
      fileName,
      playerLabel: DEFAULT_PLAYER.label,
      launchUrl: DEFAULT_PLAYER.buildUrl(syntheticStream),
    });
    setCopiedUrl(false);
  }, []);

  const activeMedia = useMemo(
    () => (openMediaId ? items.find((m) => m.id === openMediaId) ?? null : null),
    [openMediaId, items],
  );
  const activeVersions = useMemo(() => (activeMedia ? demoVersions(activeMedia) : []), [activeMedia]);
  const searchExpanded = searchOpen || search.length > 0;
  const rawError =
    accountError ?? (mediaQuery.error instanceof Error ? mediaQuery.error.message : null);
  const visibleError = rawError && rawError !== dismissedError ? rawError : null;
  const isEmptyLibrary = !mediaQuery.isPending && !mediaQuery.error && items.length === 0 && !deferredSearch;
  const isNoMatch = !mediaQuery.isPending && !mediaQuery.error && items.length === 0 && Boolean(deferredSearch);

  return (
    <div className="next-vault">
      <header className="vault-dock">
          <div className="vault-dock-inner">
            <Select.Root
              value={sort}
              onValueChange={(value) => {
                feedback(sound, "open");
                setOpenMediaId(null);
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
                    setOpenMediaId(null);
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
                userName={userName}
                player={playerId}
                onPlayerChange={(next) => {
                  setPlayerId(next);
                  savePlayer(next);
                }}
                sound={sound}
                onSoundToggle={onSoundToggle}
                accounts={accounts}
                onRequestDisconnect={setPendingDisconnect}
                onAddAccount={onAddAccount}
                onSignOut={onSignOut}
              />

              <Link
                href="/"
                title="Open legacy app"
                className="inline-flex h-[30px] items-center rounded-lg border border-white/10 bg-white/[0.04] px-2.5 text-xs font-medium text-zinc-300 transition hover:bg-white/10 hover:text-white"
              >
                App →
              </Link>
            </div>
          </div>
        </header>

        {isEmptyLibrary ? (
          <main className="next-empty-state">
            <p className="next-empty-copy">Your library is empty.</p>
            <button
              type="button"
              className="sym-play-primary"
              onClick={() => {
                feedback(sound, "open");
                setSyncPhase("syncing");
              }}
            >
              Sync library
            </button>
          </main>
        ) : isNoMatch ? (
          <main className="next-empty-state">
            <p className="next-empty-copy">No matching titles.</p>
            <button
              type="button"
              className="sym-pill"
              onClick={() => {
                feedback(sound, "close");
                setSearch("");
                setSearchOpen(false);
              }}
            >
              Clear search
            </button>
          </main>
        ) : (
          <main ref={shelfRef} className="cinema-shelf" data-has-open={openMediaId ? "true" : undefined}>
            {mediaQuery.isPending
              ? Array.from({ length: 6 }, (_, i) => (
                <div key={i} className="next-skeleton-card" aria-hidden="true" />
              ))
              : items.map((media, index) => (
                <MediaCard
                  key={media.id}
                  media={media}
                  eager={index < 6}
                  priority={index < 2 ? "high" : undefined}
                  isOpen={openMediaId === media.id}
                  registerRef={registerCardRef}
                  onToggleOpen={handleToggleOpen}
                />
              ))}

            <div className="cinema-sticky-layer">
              <AnimatePresence>
                {activeMedia && (
                  <TrailerStage
                    key={activeMedia.id}
                    media={activeMedia}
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
        {hasNextPage && <div ref={loadMoreSentinel} className="h-8" aria-hidden="true" />}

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
              onDisconnect(pendingDisconnect.id);
            }
            setPendingDisconnect(null);
          }}
          onCancel={() => {
            feedback(sound, "close");
            setPendingDisconnect(null);
          }}
        />

        <ErrorToast
          message={visibleError}
          onRetry={
            mediaQuery.error
              ? () => {
                  feedback(sound, "open");
                  setDismissedError(null);
                  void mediaQuery.refetch();
                }
              : undefined
          }
          onDismiss={() => {
            feedback(sound, "close");
            setDismissedError(rawError);
          }}
        />
      </div>
  );
}
