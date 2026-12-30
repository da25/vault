"use client";

import { useDeferredValue, useRef, useState } from "react";
import { useRouter } from "next/navigation";
import { ArrowDownAZ, ClockArrowDown, Eye, EyeOff } from "lucide-react";
import { keepPreviousData, useQueryClient } from "@tanstack/react-query";
import { parseAsArrayOf, parseAsString, parseAsStringLiteral, useQueryState } from "nuqs";
import {
  getListLibraryMoviesInfiniteQueryKey,
  useListLibraryMoviesInfinite,
} from "@/lib/api/vault";
import { VaultError, formatErrorDiagnostics } from "@/lib/http";
import { ConnectFlow } from "../accounts/ConnectFlow";
import { feedback } from "../lib/feedback";
import { useWatchlistRefresh } from "../lib/useWatchlistRefresh";
import { effectiveWatchFilter, PAGE_SIZE, type LibraryMovie } from "../lib/queries";
import { useDismissibleError } from "../lib/useDismissibleError";
import { useSyncState } from "../lib/useSyncState";
import { MediaGrid } from "../media/MediaGrid";
import { WatchStatusToggles } from "../media/WatchStatusToggles";
import { DockRightControls } from "../shell/DockRightControls";
import { SearchPill, SortSelect, VaultDock } from "../shell/ShelfControls";
import { useVaultShell } from "../shell/VaultShellContext";
import { EmptyState } from "../ui/EmptyState";
import { ErrorToast } from "../ui/ErrorToast";
import { GateStatus } from "../ui/GateStatus";
import { VaultPageTransition } from "../ui/VaultViewTransition";
import { ConnectionFilterControl } from "./ConnectionFilterControl";
import { TopBarSyncControl } from "./TopBarSyncControl";

const MEDIA_STALE_TIME_MS = 60_000;
const EMPTY_IDS: string[] = [];
const LIBRARY_SORT_OPTIONS = [
  { value: "RECENT", label: "Recent", icon: ClockArrowDown },
  { value: "TITLE", label: "A–Z", icon: ArrowDownAZ },
] as const;
const LIBRARY_SORT_VALUES = ["RECENT", "TITLE"] as const;
const WATCHED_FILTER_OPTIONS = [
  { value: "ALL", label: "All", icon: Eye },
  { value: "UNWATCHED", label: "Unwatched", icon: EyeOff },
  {
    value: "WATCHED",
    label: "Watched",
    icon: Eye,
    iconClassName: "text-emerald-300",
    triggerClassName: "!border-emerald-400/40 !text-emerald-300",
  },
] as const;
const WATCHED_FILTER_VALUES = ["ALL", "UNWATCHED", "WATCHED"] as const;

/** `/library` route view: mounts ONLY Debrid media + sync hooks. Zero Watchlist coupling. */
export function LibraryView() {
  const router = useRouter();
  const client = useQueryClient();
  const searchRef = useRef<HTMLInputElement>(null);
  const {
    debridAccounts,
    watchlistAccounts,
    sound,
    signOutError,
    isConnectionsPending,
    connectionsError,
    refetchConnections,
    refreshConnections,
  } = useVaultShell();

  const [sort, setSort] = useQueryState(
    "sort",
    parseAsStringLiteral(LIBRARY_SORT_VALUES).withDefault("RECENT"),
  );
  const [requestedWatchFilter, setWatched] = useQueryState(
    "watched",
    parseAsStringLiteral(WATCHED_FILTER_VALUES).withDefault("ALL"),
  );
  const [selectedIds, setSelectedIds] = useQueryState(
    "conn",
    parseAsArrayOf(parseAsString).withDefault(EMPTY_IDS),
  );
  const [search, setSearch] = useQueryState("q", parseAsString.withDefault(""));
  const deferredSearch = useDeferredValue(search.trim());
  const [searchOpen, setSearchOpen] = useState(false);
  const [watchError, setWatchError] = useState<{ error: unknown; count: number } | null>(null);

  const hasDebrid = !isConnectionsPending && debridAccounts.length > 0;
  const debridIdSet = new Set(debridAccounts.map((a) => a.id));
  const effectiveConnectionIds = selectedIds.filter((id) => debridIdSet.has(id));
  const activeDebridIds = debridAccounts.filter((a) => a.status === "ACTIVE").map((a) => a.id);
  const defaultSyncIds =
    activeDebridIds.length > 0 ? activeDebridIds : debridAccounts.map((a) => a.id);

  useWatchlistRefresh(watchlistAccounts[0]);
  const watched = effectiveWatchFilter(
    requestedWatchFilter,
    watchlistAccounts[0]?.status === "ACTIVE",
  );
  const mediaQuery = useListLibraryMoviesInfinite(
    {
      type: "movie",
      sort,
      watched,
      search: deferredSearch,
      connectionId: effectiveConnectionIds.length > 0 ? effectiveConnectionIds : undefined,
      limit: PAGE_SIZE,
    },
    {
      query: {
        enabled: isConnectionsPending ? selectedIds.length === 0 : hasDebrid,
        initialPageParam: undefined,
        getNextPageParam: (lastPage) => lastPage.nextCursor ?? undefined,
        placeholderData: keepPreviousData,
        staleTime: MEDIA_STALE_TIME_MS,
        refetchOnWindowFocus: false,
      },
    },
  );

  const items: LibraryMovie[] = [
    ...new Map(
      (mediaQuery.data?.pages.flatMap((page) => page.items) ?? []).map((item) => [item.id, item]),
    ).values(),
  ];

  const syncState = useSyncState({
    shelfItemCount: items.length,
    onPullUpdates: () => {
      void client.invalidateQueries({ queryKey: getListLibraryMoviesInfiniteQueryKey() });
      if (sort === "RECENT") {
        window.scrollTo({ top: 0, behavior: "smooth" });
      }
    },
  });

  const activeError = watchError?.error ?? mediaQuery.error;
  const rawError =
    (watchError?.error instanceof Error ? watchError.error.message : null) ??
    signOutError ??
    syncState.error ??
    (mediaQuery.error instanceof Error ? mediaQuery.error.message : null);
  const needsSimklAccounts =
    watchError?.error instanceof VaultError &&
    (watchError.error.status === 403 || watchError.error.status === 409);
  const { visibleMessage, dismiss, reset } = useDismissibleError(
    rawError,
    mediaQuery.errorUpdatedAt + (watchError?.count ?? 0),
  );

  if (isConnectionsPending) {
    return <GateStatus loading label="Loading library" />;
  }

  if (connectionsError) {
    return (
      <GateStatus
        error={
          connectionsError instanceof Error ? connectionsError.message : "Could not load accounts."
        }
        onRetry={refetchConnections}
      />
    );
  }

  const isPending = hasDebrid && mediaQuery.isPending;
  const hasWatchFilter = watched !== "ALL";
  const hasConnectionFilter = effectiveConnectionIds.length > 0;
  const hasBrowseableItems =
    hasDebrid &&
    (items.length > 0 ||
      Boolean(deferredSearch) ||
      hasWatchFilter ||
      hasConnectionFilter ||
      isPending);
  const isEmpty =
    hasDebrid &&
    !isPending &&
    !mediaQuery.error &&
    items.length === 0 &&
    !deferredSearch &&
    !hasWatchFilter &&
    !hasConnectionFilter;
  const isNoMatch =
    hasDebrid &&
    !isPending &&
    !mediaQuery.error &&
    items.length === 0 &&
    (Boolean(deferredSearch) || hasWatchFilter || hasConnectionFilter);
  const isEmptyError = hasDebrid && !isPending && Boolean(mediaQuery.error) && items.length === 0;
  const filterKey = `${sort}:${watched}:${deferredSearch}:${effectiveConnectionIds.join(",")}`;

  return (
    <div className="vault-app">
      <VaultDock
        left={
          <>
            {hasBrowseableItems && (
              <SortSelect
                value={sort}
                options={LIBRARY_SORT_OPTIONS}
                sound={sound}
                onChange={(next) => void setSort(next)}
              />
            )}
            {hasBrowseableItems && watchlistAccounts[0]?.status === "ACTIVE" && (
              <SortSelect
                value={watched}
                options={WATCHED_FILTER_OPTIONS}
                sound={sound}
                labelPrefix="Show"
                onChange={(next) => void setWatched(next)}
              />
            )}
            {hasBrowseableItems && debridAccounts.length > 1 && (
              <ConnectionFilterControl
                accounts={debridAccounts}
                selectedIds={effectiveConnectionIds}
                sound={sound}
                onChange={(nextIds) => void setSelectedIds(nextIds.length > 0 ? nextIds : null)}
              />
            )}
            {hasDebrid && (
              <TopBarSyncControl
                syncPhase={syncState.phase}
                sound={sound}
                accounts={debridAccounts}
                runningConnectionIds={[...syncState.runningConnectionIds]}
                onSyncTrigger={syncState.startSync}
                onSyncStop={syncState.stopSync}
                onPullNew={syncState.acknowledgeUpdates}
                onReconnectAccount={() => router.push("/account")}
              />
            )}
          </>
        }
        right={
          <>
            {hasBrowseableItems && (
              <SearchPill
                value={search}
                expanded={searchOpen || search.length > 0}
                inputRef={searchRef}
                sound={sound}
                onExpandedChange={setSearchOpen}
                onChange={(next) => void setSearch(next)}
              />
            )}
            <DockRightControls />
          </>
        }
      />

      <VaultPageTransition>
        <div className="flex-1">
          {!hasDebrid ? (
            <ConnectFlow
              sound={sound}
              capability="INVENTORY"
              onConnected={(startedSyncs) => refreshConnections(startedSyncs)}
            />
          ) : isEmpty ? (
            <EmptyState
              message={syncState.busy ? "Finding media…" : "Your library is empty."}
              action={
                !syncState.busy && (
                  <button
                    type="button"
                    className="sym-play-primary"
                    disabled={syncState.isStarting}
                    onClick={() => {
                      feedback(sound, "open");
                      syncState.startSync(defaultSyncIds);
                    }}
                  >
                    Sync library
                  </button>
                )
              }
            />
          ) : isNoMatch ? (
            <EmptyState
              message={
                deferredSearch || hasConnectionFilter
                  ? "No matching titles."
                  : watched === "WATCHED"
                    ? "No watched titles in your library."
                    : "All library titles have been watched."
              }
              action={
                <button
                  type="button"
                  className="sym-pill"
                  onClick={() => {
                    feedback(sound, "close");
                    void setSearch("");
                    void setWatched("ALL");
                    void setSelectedIds(null);
                    setSearchOpen(false);
                  }}
                >
                  {deferredSearch || hasConnectionFilter ? "Clear filters" : "Show all"}
                </button>
              }
            />
          ) : isEmptyError ? (
            <EmptyState
              message={
                mediaQuery.error instanceof Error
                  ? mediaQuery.error.message
                  : "Could not load library."
              }
              action={
                <button
                  type="button"
                  className="sym-pill"
                  onClick={() => {
                    feedback(sound, "open");
                    reset();
                    void mediaQuery.refetch();
                  }}
                >
                  Retry
                </button>
              }
            />
          ) : (
            <MediaGrid
              items={items}
              filterKey={filterKey}
              isPending={isPending}
              hasNextPage={Boolean(mediaQuery.hasNextPage)}
              isFetchingNextPage={mediaQuery.isFetchingNextPage}
              isFetchNextPageError={mediaQuery.isFetchNextPageError}
              onLoadMore={() => void mediaQuery.fetchNextPage()}
              sound={sound}
              defaultHasPlayableEntries
              renderStageFooter={(media) => (
                <WatchStatusToggles
                  mediaId={media.id}
                  status={media.watchStatus}
                  sound={sound}
                  variant="stage"
                  onError={(err) =>
                    setWatchError((prev) => ({ error: err, count: (prev?.count ?? 0) + 1 }))
                  }
                />
              )}
            />
          )}
        </div>
      </VaultPageTransition>

      <ErrorToast
        message={visibleMessage}
        diagnostics={
          visibleMessage && !needsSimklAccounts ? formatErrorDiagnostics(activeError) : null
        }
        actionLabel={needsSimklAccounts ? "Accounts" : undefined}
        onRetry={
          needsSimklAccounts
            ? () => router.push("/account")
            : mediaQuery.error
              ? () => {
                  feedback(sound, "open");
                  reset();
                  void mediaQuery.refetch();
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
