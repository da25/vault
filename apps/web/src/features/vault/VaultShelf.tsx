"use client";

import { useCallback, useDeferredValue, useEffect, useMemo, useRef, useState } from "react";
import { AnimatePresence } from "motion/react";
import { Select } from "@base-ui/react/select";
import { keepPreviousData, useQueryClient } from "@tanstack/react-query";
import { parseAsArrayOf, parseAsString, parseAsStringLiteral, useQueryState } from "nuqs";
import { Check, ChevronDown, Search, X } from "lucide-react";
import {
  getListMediaInfiniteQueryKey,
  useListMediaInfinite,
  useListProviders,
} from "@/lib/api/vault";
import { ConfirmDialog } from "./components/ConfirmDialog";
import { formatErrorDiagnostics } from "@/lib/http";
import { ErrorToast } from "./components/ErrorToast";
import { MediaCard } from "./components/MediaCard";
import { TrailerStage } from "./components/TrailerStage";
import {
  ConnectionFilterControl,
  DockRightControls,
  TopBarSyncControl,
  type ConnectedAccount,
} from "./components/VaultDock";
import { feedback } from "./lib/feedback";
import { usePlayerPreference } from "./lib/preferences";
import { PAGE_SIZE, type AppUser, type Connection, type Media, type Provider } from "./lib/queries";
import { useSyncState } from "./lib/useSyncState";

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

const SORT_OPTIONS = ["RECENT", "TITLE"] as const;
const DEFAULT_SORT = "RECENT";
const EMPTY_CONNECTION_IDS: string[] = [];
const PROVIDERS_STALE_TIME_MS = 5 * 60_000;
const MEDIA_STALE_TIME_MS = 60_000;
const LOAD_MORE_ROOT_MARGIN = "400px";
const EDITABLE_FIELD_SELECTOR = "input, textarea, select, [contenteditable]";
const OPEN_DIALOG_SELECTOR = "dialog[open]";
const PREVIEW_INTERACTIVE_SELECTOR =
  ".cinema-stage-wrap, .cinema-card, .vault-select-popup, .vault-dock, .vault-sheet-popup, .vault-toast";
const GRID_ROW_STEP = 3;
const SKELETON_CARD_COUNT = 6;
const EAGER_CARD_COUNT = 6;
const HIGH_PRIORITY_CARD_COUNT = 2;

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
  const [sort, setSort] = useQueryState(
    "sort",
    parseAsStringLiteral(SORT_OPTIONS).withDefault(DEFAULT_SORT),
  );
  const [selectedConnectionIds, setSelectedConnectionIds] = useQueryState(
    "conn",
    parseAsArrayOf(parseAsString).withDefault(EMPTY_CONNECTION_IDS),
  );
  const [search, setSearch] = useQueryState("q", parseAsString.withDefault(""));
  const deferredSearch = useDeferredValue(search.trim());
  const [searchOpen, setSearchOpen] = useState(false);
  const [openMediaId, setOpenMediaId] = useState<string | null>(null);
  const [playerId, setPlayerId] = usePlayerPreference();
  const [pendingDisconnect, setPendingDisconnect] = useState<ConnectedAccount | null>(null);
  const [dismissedError, setDismissedError] = useState<string | null>(null);

  const activeConnectionIdSet = new Set(connections.map((c) => c.id));
  const effectiveConnectionIds = selectedConnectionIds.filter((id) =>
    activeConnectionIdSet.has(id),
  );

  const providers = useListProviders({
    query: {
      staleTime: PROVIDERS_STALE_TIME_MS,
      select: (res) => res.items,
    },
  });
  const providersById = new Map((providers.data ?? []).map((p) => [p.id, p]));
  const accounts = connections.map((c) => toConnectedAccount(c, providersById));
  const activeIds = connections.filter((c) => c.status === "ACTIVE").map((c) => c.id);
  const defaultSyncConnectionIds = activeIds.length > 0 ? activeIds : connections.map((c) => c.id);
  const userName = user.displayName || user.email;

  const trailerPositions = useRef(new Map<string, number>());
  const shelfRef = useRef<HTMLElement>(null);
  const cardRefs = useRef(new Map<string, HTMLButtonElement | null>());
  const searchRef = useRef<HTMLInputElement>(null);
  const loadMoreSentinel = useRef<HTMLDivElement>(null);

  const mediaQuery = useListMediaInfinite(
    {
      type: "movie",
      sort,
      search: deferredSearch,
      connectionId: effectiveConnectionIds.length > 0 ? effectiveConnectionIds : undefined,
      limit: PAGE_SIZE,
    },
    {
      query: {
        initialPageParam: undefined,
        getNextPageParam: (lastPage) => lastPage.nextCursor ?? undefined,
        placeholderData: keepPreviousData,
        staleTime: MEDIA_STALE_TIME_MS,
        refetchOnWindowFocus: false,
      },
    },
  );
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
      { rootMargin: LOAD_MORE_ROOT_MARGIN },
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

  function handlePullUpdates() {
    setOpenMediaId(null);
    void client.invalidateQueries({ queryKey: getListMediaInfiniteQueryKey() });
    if (sort === "RECENT") {
      window.scrollTo({ top: 0, behavior: "smooth" });
    }
  }

  const syncState = useSyncState({
    shelfItemCount: items.length,
    onPullUpdates: handlePullUpdates,
  });
  const { busy } = syncState;

  const openMedia = useCallback(
    (nextId: string) => {
      feedback(sound, "open");
      setOpenMediaId(nextId);
    },
    [sound],
  );

  const openMediaIdRef = useRef<string | null>(null);
  useEffect(() => {
    openMediaIdRef.current = openMediaId;
  }, [openMediaId]);

  const closePreview = useCallback(() => {
    const prevId = openMediaIdRef.current;
    if (!prevId) return;
    feedback(sound, "close");
    cardRefs.current.get(prevId)?.focus({ preventScroll: true });
    setOpenMediaId(null);
  }, [sound]);

  // Keep latest navigation state in a ref so the global keydown listener binds once.
  const navRef = useRef({ openMediaId, items, sound });
  useEffect(() => {
    navRef.current = { openMediaId, items, sound };
  }, [openMediaId, items, sound]);

  useEffect(() => {
    function onKeyDown(event: KeyboardEvent) {
      const target = event.target;
      const inField =
        target instanceof HTMLElement && Boolean(target.closest(EDITABLE_FIELD_SELECTOR));
      const dialogOpen = Boolean(document.querySelector(OPEN_DIALOG_SELECTOR));
      if (
        event.key === "/" &&
        !event.metaKey &&
        !event.ctrlKey &&
        !event.altKey &&
        !inField &&
        !dialogOpen
      ) {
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
              ? GRID_ROW_STEP
              : event.key === "ArrowUp"
                ? -GRID_ROW_STEP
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
      if (target.closest(PREVIEW_INTERACTIVE_SELECTOR)) {
        return;
      }
      closePreview();
    }
    document.addEventListener("pointerdown", onPointerDown);
    return () => document.removeEventListener("pointerdown", onPointerDown);
  }, [openMediaId, closePreview]);

  function registerCardRef(id: string, el: HTMLButtonElement | null) {
    if (el) {
      cardRefs.current.set(id, el);
    } else {
      cardRefs.current.delete(id);
    }
  }

  function handleToggleOpen(id: string, currentlyOpen: boolean) {
    if (currentlyOpen) {
      closePreview();
    } else {
      openMedia(id);
    }
  }

  const activeMedia = openMediaId ? (items.find((m) => m.id === openMediaId) ?? null) : null;
  const searchExpanded = searchOpen || search.length > 0;
  const rawError =
    accountError ??
    syncState.error ??
    (mediaQuery.error instanceof Error ? mediaQuery.error.message : null);
  const visibleError = rawError && rawError !== dismissedError ? rawError : null;
  const isEmptyLibrary =
    !mediaQuery.isPending && !mediaQuery.error && items.length === 0 && !deferredSearch;
  const isNoMatch =
    !mediaQuery.isPending && !mediaQuery.error && items.length === 0 && Boolean(deferredSearch);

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
                void setSort(value === "TITLE" ? "TITLE" : "RECENT");
              }}
            >
              <Select.Trigger className="vault-select-trigger" aria-label="Sort media">
                <Select.Value>{sort === "TITLE" ? "A–Z" : "Recent"}</Select.Value>
                <Select.Icon className="vault-select-icon">
                  <ChevronDown size={13} />
                </Select.Icon>
              </Select.Trigger>
              <Select.Portal>
                <Select.Positioner
                  alignItemWithTrigger={false}
                  side="bottom"
                  align="start"
                  sideOffset={6}
                  className="vault-select-layer"
                >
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
                selectedIds={effectiveConnectionIds}
                sound={sound}
                onChange={(nextIds) => {
                  setOpenMediaId(null);
                  void setSelectedConnectionIds(nextIds.length > 0 ? nextIds : null);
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
                    void setSearch("");
                    setSearchOpen(false);
                    searchRef.current?.blur();
                  }
                }}
                onChange={(e) => {
                  setOpenMediaId(null);
                  void setSearch(e.target.value);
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
                    void setSearch("");
                    searchRef.current?.focus();
                  }}
                >
                  <X size={12} aria-hidden="true" />
                </button>
              )}
            </div>

            <TopBarSyncControl
              syncPhase={syncState.phase}
              sound={sound}
              accounts={accounts}
              runningConnectionIds={[...syncState.runningConnectionIds]}
              onSyncTrigger={syncState.startSync}
              onSyncStop={syncState.stopSync}
              onPullNew={syncState.acknowledgeUpdates}
              onReconnectAccount={onReconnectAccount}
            />

            <DockRightControls
              userName={userName}
              player={playerId}
              onPlayerChange={(next) => {
                setPlayerId(next);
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
              disabled={syncState.isStarting}
              onClick={() => {
                feedback(sound, "open");
                syncState.startSync(defaultSyncConnectionIds);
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
              void setSearch("");
              setSearchOpen(false);
            }}
          >
            Clear search
          </button>
        </main>
      ) : (
        <main
          ref={shelfRef}
          className="cinema-shelf"
          data-has-open={openMediaId ? "true" : undefined}
        >
          {mediaQuery.isPending
            ? Array.from({ length: SKELETON_CARD_COUNT }, (_, i) => (
                <div key={i} className="vault-skeleton-card" aria-hidden="true" />
              ))
            : items.map((media, index) => (
                <MediaCard
                  key={media.id}
                  media={media}
                  eager={index < EAGER_CARD_COUNT}
                  priority={index < HIGH_PRIORITY_CARD_COUNT ? "high" : undefined}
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
                  connectionIds={effectiveConnectionIds}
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
        title={
          pendingDisconnect ? `Disconnect ${pendingDisconnect.accountName}?` : "Disconnect account?"
        }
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
        diagnostics={visibleError ? formatErrorDiagnostics(mediaQuery.error) : null}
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
