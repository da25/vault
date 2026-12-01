"use client";

import { useCallback, useDeferredValue, useEffect, useMemo, useRef, useState } from "react";
import { AnimatePresence } from "motion/react";
import { Select } from "@base-ui/react/select";
import { useInfiniteQuery, useMutation, useQuery, useQueryClient } from "@tanstack/react-query";
import { Check, ChevronDown, Search, X } from "lucide-react";
import { api, unwrap, VaultError } from "@/lib/client";
import { ConfirmDialog } from "./components/ConfirmDialog";
import { ErrorToast } from "./components/ErrorToast";
import { MediaCard } from "./components/MediaCard";
import { TrailerStage } from "./components/TrailerStage";
import {
  ConnectionFilterControl,
  DockRightControls,
  TopBarSyncControl,
  type ConnectedAccount,
  type SyncPhase,
} from "./components/VaultDock";
import { feedback } from "./lib/feedback";
import { readSavedPlayer, savePlayer, type PlayerId } from "./lib/preferences";
import {
  isSyncRunning,
  latestSyncsQuery,
  mediaListQuery,
  providersQuery,
  queryKeys,
  type AppUser,
  type Connection,
  type Media,
  type MediaSort,
  type Provider,
} from "./lib/queries";

function toConnectedAccount(
  connection: Connection,
  providersById: Map<string, Provider>,
): ConnectedAccount {
  const provider = providersById.get(connection.provider);
  return {
    id: connection.id,
    provider: connection.provider,
    providerLabel: provider?.displayName ?? connection.provider,
    logoUrl: provider?.logoUrl,
    accountName: connection.externalAccountId,
    status: connection.status,
    lastSyncedAt: connection.lastSyncedAt,
  };
}

export function VaultShelf({
  user,
  connections,
  sound,
  onSoundToggle,
  onAddAccount,
  onReconnectAccount,
  onDisconnect,
  onSignOut,
  accountError,
}: {
  user: AppUser;
  connections: Connection[];
  sound: boolean;
  onSoundToggle: () => void;
  onAddAccount: () => void;
  onReconnectAccount: (id: string) => void;
  onDisconnect: (id: string) => void;
  onSignOut: () => void;
  accountError?: string | null;
}) {
  const client = useQueryClient();
  const [sort, setSort] = useState<MediaSort>("RECENT");
  const [selectedConnectionIds, setSelectedConnectionIds] = useState<string[]>([]);
  const [search, setSearch] = useState("");
  const deferredSearch = useDeferredValue(search.trim());
  const [searchOpen, setSearchOpen] = useState(false);
  const [openMediaId, setOpenMediaId] = useState<string | null>(null);
  const [playerId, setPlayerId] = useState<PlayerId>(readSavedPlayer);
  const [hasNewUpdates, setHasNewUpdates] = useState(false);
  const [pendingDisconnect, setPendingDisconnect] = useState<ConnectedAccount | null>(null);
  const [dismissedError, setDismissedError] = useState<string | null>(null);

  const providers = useQuery(providersQuery(true));
  const providersById = useMemo(
    () => new Map((providers.data ?? []).map((p) => [p.id, p])),
    [providers.data],
  );
  const accounts = useMemo(
    () => connections.map((c) => toConnectedAccount(c, providersById)),
    [connections, providersById],
  );
  const defaultSyncConnectionIds = useMemo(() => {
    const activeIds = connections.filter((c) => c.status === "ACTIVE").map((c) => c.id);
    return activeIds.length > 0 ? activeIds : connections.map((c) => c.id);
  }, [connections]);
  const userName = user.displayName || user.email;

  const trailerPositions = useRef(new Map<string, number>());
  const shelfRef = useRef<HTMLElement>(null);
  const cardRefs = useRef(new Map<string, HTMLButtonElement | null>());
  const searchRef = useRef<HTMLInputElement>(null);
  const loadMoreSentinel = useRef<HTMLDivElement>(null);

  const syncStatus = useQuery(latestSyncsQuery());
  const syncList = useMemo(() => syncStatus.data ?? [], [syncStatus.data]);
  const runningSyncs = useMemo(() => syncList.filter(isSyncRunning), [syncList]);
  const runningByConnection = useMemo(
    () => new Map(runningSyncs.map((s) => [s.connectionId, s])),
    [runningSyncs],
  );
  const latest = syncList[0] ?? null;
  const busy = runningSyncs.length > 0;

  const sync = useMutation({
    mutationFn: async (connectionIds: string[]) =>
      unwrap(await api.POST("/api/syncs", { body: { connectionIds } })).items,
    retry: false,
    onSuccess: (started) => {
      setHasNewUpdates(false);
      client.setQueryData(queryKeys.sync, started);
    },
    onError: (err) => {
      if (err instanceof VaultError && err.status === 409) {
        void client.invalidateQueries({ queryKey: queryKeys.connections });
      }
    },
    onSettled: () => {
      void client.invalidateQueries({ queryKey: queryKeys.sync });
    },
  });

  const cancelSync = useMutation({
    mutationFn: async (ids: string[]) => {
      await Promise.all(
        ids.map(async (id) =>
          unwrap(await api.POST("/api/syncs/{id}/cancel", { params: { path: { id } } })),
        ),
      );
    },
    onSettled: () => {
      void client.invalidateQueries({ queryKey: queryKeys.sync });
    },
  });

  const mediaQuery = useInfiniteQuery(mediaListQuery(sort, deferredSearch, selectedConnectionIds));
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

  // When a sync finishes: auto-populate an empty shelf, or light up the solid-white refresh button.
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
    if (latest?.status === "FAILED") {
      void client.invalidateQueries({ queryKey: queryKeys.connections });
    }
    if (itemCountRef.current === 0) {
      void client.invalidateQueries({ queryKey: queryKeys.media });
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

  // Keep latest navigation state in a ref so the global keydown listener binds once.
  const navRef = useRef({ openMediaId, items, sound });
  useEffect(() => {
    navRef.current = { openMediaId, items, sound };
  }, [openMediaId, items, sound]);

  useEffect(() => {
    function onKeyDown(event: KeyboardEvent) {
      const target = event.target;
      const inField = target instanceof HTMLElement && Boolean(target.closest("input, textarea, select, [contenteditable]"));
      const dialogOpen = Boolean(document.querySelector("dialog[open]"));
      if (event.key === "/" && !event.metaKey && !event.ctrlKey && !event.altKey && !inField && !dialogOpen) {
        event.preventDefault();
        feedback(navRef.current.sound, "open");
        setSearchOpen(true);
        requestAnimationFrame(() => searchRef.current?.focus());
        return;
      }
      const { openMediaId: activeId, items: list } = navRef.current;
      if (!activeId || inField || dialogOpen) return;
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
      if (target.closest(".cinema-stage-wrap, .cinema-card, .vault-select-popup, .vault-dock, .vault-sheet-popup, .vault-toast")) {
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
  const searchExpanded = searchOpen || search.length > 0;
  const syncPhase: SyncPhase = busy ? "syncing" : hasNewUpdates ? "ready" : "idle";
  const runError =
    latest?.status === "FAILED" || latest?.status === "TIMED_OUT" || latest?.status === "TERMINATED"
      ? "Sync stopped before finishing."
      : null;
  const rawError =
    accountError ??
    (sync.error instanceof Error ? sync.error.message : null) ??
    (cancelSync.error instanceof Error ? cancelSync.error.message : null) ??
    (syncStatus.error instanceof Error ? syncStatus.error.message : null) ??
    runError ??
    (mediaQuery.error instanceof Error ? mediaQuery.error.message : null);
  const visibleError = rawError && rawError !== dismissedError ? rawError : null;
  const isEmptyLibrary = !mediaQuery.isPending && !mediaQuery.error && items.length === 0 && !deferredSearch;
  const isNoMatch = !mediaQuery.isPending && !mediaQuery.error && items.length === 0 && Boolean(deferredSearch);

  return (
    <div className="vault-app">
      <header className="vault-dock">
        <div className="vault-dock-inner">
          <div className="flex items-center gap-2">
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
                <Select.Positioner alignItemWithTrigger={false} side="bottom" align="start" sideOffset={6} className="vault-select-layer">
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

            {accounts.length > 0 && (
              <ConnectionFilterControl
                accounts={accounts}
                selectedIds={selectedConnectionIds}
                sound={sound}
                onChange={(nextIds) => {
                  setOpenMediaId(null);
                  setSelectedConnectionIds(nextIds);
                }}
              />
            )}
          </div>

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
                name="search"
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
              accounts={accounts}
              runningConnectionIds={[...runningByConnection.keys()]}
              onSyncTrigger={(ids) => sync.mutate(ids)}
              onSyncStop={(connectionId) => {
                if (connectionId) {
                  const target = runningByConnection.get(connectionId);
                  if (target) cancelSync.mutate([target.id]);
                } else if (runningSyncs.length > 0) {
                  cancelSync.mutate(runningSyncs.map((s) => s.id));
                }
              }}
              onPullNew={() => {
                setOpenMediaId(null);
                setHasNewUpdates(false);
                void client.invalidateQueries({ queryKey: queryKeys.media });
                if (sort === "RECENT") {
                  window.scrollTo({ top: 0, behavior: "smooth" });
                }
              }}
              onReconnectAccount={onReconnectAccount}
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
              onReconnectAccount={onReconnectAccount}
              onRequestDisconnect={setPendingDisconnect}
              onAddAccount={onAddAccount}
              onSignOut={onSignOut}
            />
          </div>
        </div>
      </header>

      {isEmptyLibrary ? (
        <main className="vault-empty-state">
          <p className="vault-empty-copy">{busy ? "Finding media…" : "Your library is empty."}</p>
          {!busy && (
            <button
              type="button"
              className="sym-play-primary"
              disabled={sync.isPending}
              onClick={() => {
                feedback(sound, "open");
                sync.mutate(defaultSyncConnectionIds);
              }}
            >
              Sync library
            </button>
          )}
        </main>
      ) : isNoMatch ? (
        <main className="vault-empty-state">
          <p className="vault-empty-copy">No matching titles.</p>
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
              <div key={i} className="vault-skeleton-card" aria-hidden="true" />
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
                  accounts={accounts}
                  connectionIds={selectedConnectionIds}
                  player={playerId}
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
