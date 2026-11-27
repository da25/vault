"use client";

import { RequestError } from "@/features/RequestError";
import { useCallback, useDeferredValue, useEffect, useMemo, useRef, useState } from "react";
import { useInfiniteQuery, useMutation, useQuery, useQueryClient } from "@tanstack/react-query";
import { Menu } from "@base-ui/react/menu";
import { Select } from "@base-ui/react/select";
import { AnimatePresence, motion, MotionConfig } from "motion/react";
import {
  ArrowDownToLine,
  Check,
  ChevronDown,
  Ellipsis,
  LoaderCircle,
  LogOut,
  Plus,
  RefreshCw,
  Search,
  Square,
  Unlink,
  Volume2,
  VolumeX,
  X,
} from "lucide-react";
import { api, logout, requireSuccess, unwrap } from "@/lib/client";
import { feedback, warmFeedback } from "./feedback";
import { MediaCard } from "./MediaCard";
import { PLAYER_OPTIONS, readSavedPlayer, savePlayer, type PlayerHandler } from "./players";
import {
  mediaKey,
  currentSyncQuery,
  isRunning,
  PAGE_SIZE,
  syncKey,
  type AppUser,
  type Connection,
  type MediaSort,
  type Sync,
} from "./queries";
import { TrailerStage } from "./TrailerStage";

function connectionLabel(connection: Connection): string {
  return connection.externalAccountId || connection.id;
}

export function MediaLibrary({
  user,
  connections,
  onDisconnected,
  onSignedOut,
  onAddConnection,
}: {
  user: AppUser;
  connections: Connection[];
  onDisconnected: () => void;
  onSignedOut: () => void;
  onAddConnection: () => void;
}) {
  const account = user.displayName || user.email;
  const client = useQueryClient();
  const [sort, setSort] = useState<MediaSort>("RECENT");
  const [search, setSearch] = useState("");
  const deferredSearch = useDeferredValue(search.trim());
  const [searchOpen, setSearchOpen] = useState(false);
  const [sound, setSound] = useState(true);
  const [player, setPlayer] = useState<PlayerHandler>(readSavedPlayer);
  const [openMediaId, setOpenMediaId] = useState<string | null>(null);
  const [hasNewUpdates, setHasNewUpdates] = useState(false);
  const [dismissedProblem, setDismissedProblem] = useState<string | null>(null);

  const shelfRef = useRef<HTMLDivElement>(null);
  const cardRefs = useRef(new Map<string, HTMLButtonElement | null>());
  const trailerPositions = useRef(new Map<string, number>());
  const searchField = useRef<HTMLInputElement>(null);
  const loadMoreSentinel = useRef<HTMLDivElement>(null);
  const autoSyncRequested = useRef(false);

  // Pre-decode soundcn buffers once on first user interaction.
  useEffect(() => {
    const warm = () => warmFeedback();
    window.addEventListener("pointerdown", warm, { once: true, passive: true });
    return () => window.removeEventListener("pointerdown", warm);
  }, []);

  const syncStatus = useQuery(currentSyncQuery());
  const latest = syncStatus.data;
  const busy = isRunning(latest);

  // Quietly trigger cooldown-aware background sync once per session mount.
  useEffect(() => {
    if (autoSyncRequested.current || connections.length === 0) return;
    autoSyncRequested.current = true;
    void api.POST("/api/sync/auto").then((res) => {
      if (res.response.status === 202 && res.data) {
        const optimistic: Sync = { runId: res.data.runId, status: "RUNNING", result: null };
        client.setQueryData(syncKey, optimistic);
      }
    }).catch(() => {
      // Auto-sync is best-effort; manual sync remains available in the menu.
    });
  }, [connections.length, client]);

  const mediaQuery = useInfiniteQuery({
    queryKey: [...mediaKey, "list", sort, deferredSearch],
    initialPageParam: undefined as string | undefined,
    queryFn: async ({ pageParam, signal }) =>
      unwrap(
        await api.GET("/api/media", {
          params: { query: { type: "movie", sort, search: deferredSearch, cursor: pageParam, limit: PAGE_SIZE } },
          signal,
        }),
      ),
    getNextPageParam: (last) => last.nextCursor ?? undefined,
  });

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

  const sync = useMutation({
    mutationFn: async () => unwrap(await api.POST("/api/sync")),
    retry: false,
    onSuccess: (started) => {
      setHasNewUpdates(false);
      const optimistic: Sync = { runId: started.runId, status: "RUNNING", result: null };
      client.setQueryData(syncKey, optimistic);
    },
    onSettled: () => {
      void client.invalidateQueries({ queryKey: syncKey });
    },
  });

  const cancel = useMutation({
    mutationFn: async (runId: string) =>
      requireSuccess(await api.POST("/api/sync/{runId}/cancel", { params: { path: { runId } } })),
    onSettled: () => {
      void client.invalidateQueries({ queryKey: syncKey });
    },
  });

  const disconnect = useMutation({
    mutationFn: async (id: string) =>
      requireSuccess(await api.DELETE("/api/connections/{id}", { params: { path: { id } } })),
    onSuccess: onDisconnected,
  });

  const signOut = useMutation({
    mutationFn: logout,
    onSuccess: onSignedOut,
  });

  const items = useMemo(
    () => [
      ...new Map(
        (mediaQuery.data?.pages.flatMap((page) => page.items) ?? []).map((item) => [item.id, item]),
      ).values(),
    ],
    [mediaQuery.data],
  );

  // Only poll /api/media while syncing an empty library so returning users never hammer Postgres.
  useEffect(() => {
    if (!busy || items.length > 0) return;
    const timer = window.setInterval(() => {
      void client.invalidateQueries({ queryKey: mediaKey });
    }, 10_000);
    return () => window.clearInterval(timer);
  }, [busy, items.length, client]);

  // When a sync finishes: auto-populate an empty shelf, or surface `⤓ New` by intent if changes occurred.
  const prevBusyRef = useRef(busy);
  const itemCountRef = useRef(items.length);
  useEffect(() => {
    itemCountRef.current = items.length;
  }, [items.length]);

  useEffect(() => {
    const wasBusy = prevBusyRef.current;
    prevBusyRef.current = busy;
    if (!wasBusy || busy) return;

    const changed = Boolean(latest?.result && (latest.result.identified > 0 || latest.result.removed > 0));
    if (itemCountRef.current === 0) {
      void client.invalidateQueries({ queryKey: mediaKey });
    } else if (changed) {
      queueMicrotask(() => setHasNewUpdates(true));
    }
  }, [busy, latest, client]);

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

  const navRef = useRef({ openMediaId, items, sound });
  useEffect(() => {
    navRef.current = { openMediaId, items, sound };
  }, [openMediaId, items, sound]);

  useEffect(() => {
    function onKeyDown(event: KeyboardEvent) {
      const target = event.target;
      const inField =
        target instanceof HTMLElement &&
        Boolean(target.closest("input, textarea, select, [contenteditable]"));
      const overlayOpen = Boolean(document.querySelector('dialog[open], [role="menu"]'));

      if (event.key === "/" && !event.metaKey && !event.ctrlKey && !event.altKey && !inField && !overlayOpen) {
        event.preventDefault();
        feedback(navRef.current.sound, "open");
        setSearchOpen(true);
        requestAnimationFrame(() => searchField.current?.focus());
        return;
      }

      const { openMediaId: activeId, items: list } = navRef.current;
      if (!activeId || inField || overlayOpen) return;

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

  // Click outside the open stage, cards, dropdowns, or top dock to close.
  useEffect(() => {
    if (!openMediaId) return;
    function onPointerDown(event: PointerEvent) {
      if (event.button !== 0) return;
      const target = event.target;
      if (!(target instanceof Element)) return;
      if (target.closest(".cinema-stage-wrap, .cinema-card, .studio-select-popup, .studio-menu-popup, .studio-dock, .studio-toast")) {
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

  const activeMedia = useMemo(
    () => (openMediaId ? items.find((m) => m.id === openMediaId) ?? null : null),
    [openMediaId, items],
  );

  const empty = !mediaQuery.isPending && !mediaQuery.error && !items.length;
  const runProblem =
    latest?.status === "FAILED" || latest?.status === "TIMED_OUT" || latest?.status === "TERMINATED"
      ? "Sync stopped before finishing. Try syncing again."
      : undefined;
  const problem = sync.error || cancel.error || disconnect.error || signOut.error || syncStatus.error || runProblem;
  const searchExpanded = searchOpen || search.length > 0;

  return (
    <MotionConfig reducedMotion="user">
      <div className="media-library">
        <header className="studio-dock">
          <div className="studio-dock-inner">
            <div className="flex items-center gap-2">
              <h1 className="sr-only">Real Debrid Vault</h1>
              <Select.Root
                value={sort}
                onValueChange={(value) => {
                  feedback(sound, "open");
                  setOpenMediaId(null);
                  setSort(value === "TITLE" ? "TITLE" : "RECENT");
                }}
              >
                <Select.Trigger className="studio-select-trigger" aria-label="Sort media">
                  <Select.Value>{sort === "TITLE" ? "A–Z" : "Recent"}</Select.Value>
                  <Select.Icon className="studio-select-icon">
                    <ChevronDown size={13} />
                  </Select.Icon>
                </Select.Trigger>
                <Select.Portal>
                  <Select.Positioner alignItemWithTrigger={false} side="bottom" align="start" sideOffset={6} className="z-50">
                    <Select.Popup className="studio-select-popup">
                      <Select.List className="flex flex-col gap-0.5">
                        <Select.Item value="RECENT" className="studio-select-item">
                          <Select.ItemText>Recent</Select.ItemText>
                          <Select.ItemIndicator>
                            <Check size={13} />
                          </Select.ItemIndicator>
                        </Select.Item>
                        <Select.Item value="TITLE" className="studio-select-item">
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

              <AnimatePresence mode="wait">
                {busy && (
                  <motion.span
                    key="syncing"
                    role="status"
                    aria-label="Pulling library updates"
                    title="Pulling library updates"
                    initial={{ opacity: 0, scale: 0.85 }}
                    animate={{ opacity: 1, scale: 1 }}
                    exit={{ opacity: 0, scale: 0.85 }}
                    transition={{ duration: 0.16, ease: "easeOut" }}
                    className="grid h-[30px] w-[30px] place-items-center text-zinc-400"
                  >
                    <LoaderCircle size={14} className="motion-safe:animate-spin [animation-duration:1.8s]" aria-hidden="true" />
                  </motion.span>
                )}
                {!busy && hasNewUpdates && (
                  <motion.button
                    key="new-updates"
                    type="button"
                    initial={{ opacity: 0, x: -6, scale: 0.94 }}
                    animate={{ opacity: 1, x: 0, scale: 1 }}
                    exit={{ opacity: 0, x: -4, scale: 0.94 }}
                    transition={{ duration: 0.18, ease: "easeOut" }}
                    className="studio-updated-pill"
                    aria-label="Pull new titles onto shelf"
                    title="New titles ready — click to pull"
                    onClick={() => {
                      feedback(sound, "open");
                      setOpenMediaId(null);
                      setHasNewUpdates(false);
                      void client.invalidateQueries({ queryKey: mediaKey });
                      if (sort === "RECENT") {
                        window.scrollTo({ top: 0, behavior: "smooth" });
                      }
                    }}
                  >
                    <ArrowDownToLine size={12} aria-hidden="true" />
                    <span>New</span>
                  </motion.button>
                )}
              </AnimatePresence>
            </div>

            <div className="flex items-center gap-2">
              <div
                className="studio-search-pill"
                data-expanded={searchExpanded || undefined}
                onBlur={(e) => {
                  if (!e.currentTarget.contains(e.relatedTarget) && search.trim() === "") {
                    setSearchOpen(false);
                  }
                }}
              >
                <button
                  type="button"
                  className="studio-search-toggle"
                  aria-label="Search media"
                  title="Search (/)"
                  onClick={() => {
                    if (!searchExpanded) feedback(sound, "open");
                    setSearchOpen(true);
                    requestAnimationFrame(() => searchField.current?.focus());
                  }}
                >
                  <Search size={14} aria-hidden="true" />
                </button>
                <input
                  ref={searchField}
                  type="search"
                  value={search}
                  maxLength={150}
                  tabIndex={searchExpanded ? 0 : -1}
                  onFocus={() => setSearchOpen(true)}
                  onKeyDown={(e) => {
                    if (e.key === "Escape") {
                      e.preventDefault();
                      feedback(sound, "close");
                      setSearch("");
                      setSearchOpen(false);
                      searchField.current?.blur();
                    }
                  }}
                  onChange={(event) => {
                    setOpenMediaId(null);
                    setSearch(event.target.value);
                  }}
                  placeholder="Search"
                  aria-label="Search media"
                  className="studio-search-input"
                />
                {search.length > 0 && (
                  <button
                    type="button"
                    className="studio-search-clear"
                    aria-label="Clear search"
                    onMouseDown={(e) => e.preventDefault()}
                    onClick={() => {
                      feedback(sound, "close");
                      setSearch("");
                      searchField.current?.focus();
                    }}
                  >
                    <X size={12} aria-hidden="true" />
                  </button>
                )}
              </div>

              <Menu.Root>
                <Menu.Trigger className="dock-icon-btn" aria-label="Library options" title="Library options">
                  <Ellipsis size={16} aria-hidden="true" />
                </Menu.Trigger>
                <Menu.Portal>
                  <Menu.Positioner align="end" sideOffset={6} className="studio-menu-positioner">
                    <Menu.Popup className="studio-menu-popup">
                      <Menu.RadioGroup
                        className="studio-segmented"
                        aria-label="Player"
                        value={player}
                        onValueChange={(value) => {
                          if (value === "iina" || value === "infuse" || value === "vlc") {
                            setPlayer(value);
                            savePlayer(value);
                            feedback(sound, "open");
                          }
                        }}
                      >
                        {PLAYER_OPTIONS.map((option) => (
                          <Menu.RadioItem
                            key={option.id}
                            value={option.id}
                            closeOnClick={false}
                            className="studio-segment"
                          >
                            {option.label}
                          </Menu.RadioItem>
                        ))}
                      </Menu.RadioGroup>

                      <Menu.Separator className="studio-menu-separator" />

                      <Menu.Group>
                        {busy && latest ? (
                          <Menu.Item
                            className="studio-menu-item"
                            disabled={cancel.isPending}
                            onClick={() => {
                              feedback(sound, "close");
                              cancel.mutate(latest.runId);
                            }}
                          >
                            <span className="studio-menu-item-main">
                              <Square size={12} className="studio-menu-icon" aria-hidden="true" />
                              <span>Stop sync</span>
                            </span>
                          </Menu.Item>
                        ) : (
                          <Menu.Item
                            className="studio-menu-item"
                            disabled={sync.isPending || connections.length === 0}
                            onClick={() => {
                              feedback(sound, "open");
                              sync.mutate();
                            }}
                          >
                            <span className="studio-menu-item-main">
                              <RefreshCw size={13} className="studio-menu-icon" aria-hidden="true" />
                              <span>Sync</span>
                            </span>
                          </Menu.Item>
                        )}
                        <Menu.CheckboxItem
                          className="studio-menu-item"
                          checked={sound}
                          closeOnClick={false}
                          onCheckedChange={(next) => {
                            if (next) warmFeedback();
                            feedback(next, "open");
                            setSound(next);
                          }}
                        >
                          <span className="studio-menu-item-main">
                            {sound ? (
                              <Volume2 size={13} className="studio-menu-icon" aria-hidden="true" />
                            ) : (
                              <VolumeX size={13} className="studio-menu-icon" aria-hidden="true" />
                            )}
                            <span>Sounds</span>
                          </span>
                          <span className="studio-menu-dot" data-on={sound || undefined} aria-hidden="true" />
                        </Menu.CheckboxItem>
                      </Menu.Group>

                      <Menu.Separator className="studio-menu-separator" />

                      <Menu.Group>
                        {account && <Menu.GroupLabel className="studio-menu-label">{account}</Menu.GroupLabel>}
                        <Menu.Item className="studio-menu-item" onClick={onAddConnection}>
                          <span className="studio-menu-item-main">
                            <Plus size={13} className="studio-menu-icon" aria-hidden="true" />
                            <span>Add account</span>
                          </span>
                        </Menu.Item>
                        {connections.map((connection) => (
                          <Menu.Item
                            key={connection.id}
                            className="studio-menu-item"
                            disabled={disconnect.isPending}
                            onClick={() => disconnect.mutate(connection.id)}
                          >
                            <span className="studio-menu-item-main">
                              <Unlink size={13} className="studio-menu-icon" aria-hidden="true" />
                              <span>
                                {connections.length === 1 ? "Disconnect" : `Disconnect ${connectionLabel(connection)}`}
                              </span>
                            </span>
                          </Menu.Item>
                        ))}
                        <Menu.Item
                          className="studio-menu-item"
                          disabled={signOut.isPending}
                          onClick={() => signOut.mutate()}
                        >
                          <span className="studio-menu-item-main">
                            <LogOut size={13} className="studio-menu-icon" aria-hidden="true" />
                            <span>Sign out</span>
                          </span>
                        </Menu.Item>
                      </Menu.Group>
                    </Menu.Popup>
                  </Menu.Positioner>
                </Menu.Portal>
              </Menu.Root>
            </div>
          </div>
        </header>

        {mediaQuery.error && items.length === 0 ? (
          <div className="shelf-empty">
            <RequestError className="vault-gate-error" error={mediaQuery.error} />
            <button type="button" className="sym-pill" onClick={() => mediaQuery.refetch()}>
              Retry
            </button>
          </div>
        ) : empty ? (
          <div className="shelf-empty">
            <p>{search ? "No media found." : busy ? "Finding media…" : "Your library is empty."}</p>
            {!search && !busy && (
              <button
                type="button"
                className="sym-play-primary"
                disabled={sync.isPending || connections.length === 0}
                onClick={() => sync.mutate()}
              >
                Sync library
              </button>
            )}
          </div>
        ) : (
          <main ref={shelfRef} className="cinema-shelf" data-has-open={activeMedia ? "true" : undefined}>
            {mediaQuery.isPending
              ? Array.from({ length: 6 }, (_, i) => (
                <div key={i} className="cinema-skeleton" aria-hidden="true" />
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
                    player={player}
                    sound={sound}
                    shelfRef={shelfRef}
                    cardRefs={cardRefs}
                    trailerPositions={trailerPositions}
                    onClose={closePreview}
                  />
                )}
              </AnimatePresence>
            </div>
          </main>
        )}
        {hasNextPage && <div ref={loadMoreSentinel} className="h-8" aria-hidden="true" />}

        {problem && (() => {
          const message = typeof problem === "string" ? problem : problem.message;
          if (dismissedProblem === message) return null;
          return (
            <div className="studio-toast" role="alert">
              <span>{message}</span>
              <button
                type="button"
                className="studio-toast-close"
                aria-label="Dismiss error"
                onClick={() => setDismissedProblem(message)}
              >
                <X size={12} aria-hidden="true" />
              </button>
            </div>
          );
        })()}
      </div>
    </MotionConfig>
  );
}
