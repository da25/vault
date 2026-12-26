"use client";

import { useDeferredValue, useRef, useState } from "react";
import { ArrowDownAZ, CalendarArrowDown, ClockArrowDown } from "lucide-react";
import { parseAsString, parseAsStringLiteral, useQueryState } from "nuqs";
import { formatErrorDiagnostics } from "@/lib/http";
import { ConnectFlow } from "../accounts/ConnectFlow";
import { feedback } from "../lib/feedback";
import { useDismissibleError } from "../lib/useDismissibleError";
import {
  useWatchlistInfinite,
  watchlistToMedia,
  type WatchlistMedia,
  type WatchlistSort,
} from "../lib/watchlist";
import { MediaGrid } from "../media/MediaGrid";
import { LibraryPlaybackBar } from "../library/LibraryPlaybackBar";
import { DockRightControls } from "../shell/DockRightControls";
import {
  SearchPill,
  SortSelect,
  VaultDock,
  VaultTabs,
  type SortOption,
} from "../shell/ShelfControls";
import { useVaultShell } from "../shell/VaultShellContext";
import { EmptyState } from "../ui/EmptyState";
import { ErrorToast } from "../ui/ErrorToast";
import { GateStatus } from "../ui/GateStatus";
import { WatchlistActionsBar } from "./WatchlistActionsBar";

const EMPTY_IDS: string[] = [];
const WATCHLIST_SORT_OPTIONS: readonly SortOption<WatchlistSort>[] = [
  { value: "RELEASED", label: "Recently released", icon: CalendarArrowDown },
  { value: "RECENT", label: "Recently added", icon: ClockArrowDown },
  { value: "TITLE", label: "A–Z", icon: ArrowDownAZ },
];
const WATCHLIST_SORT_VALUES = ["RELEASED", "RECENT", "TITLE"] as const;

/** `/watchlist` route view: mounts ONLY Simkl watchlist hooks. Zero Library/Sync overhead. */
export function WatchlistView() {
  const searchRef = useRef<HTMLInputElement>(null);
  const {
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
    parseAsStringLiteral(WATCHLIST_SORT_VALUES).withDefault("RELEASED"),
  );
  const [search, setSearch] = useQueryState("q", parseAsString.withDefault(""));
  const deferredSearch = useDeferredValue(search.trim());
  const [searchOpen, setSearchOpen] = useState(false);

  const watchlistQuery = useWatchlistInfinite({
    sort,
    search: deferredSearch,
    enabled: true,
  });

  const rawError =
    signOutError ?? (watchlistQuery.error instanceof Error ? watchlistQuery.error.message : null);
  const { visibleMessage, dismiss, reset } = useDismissibleError(
    rawError,
    watchlistQuery.errorUpdatedAt,
  );

  if (isConnectionsPending) {
    return <GateStatus loading label="Loading watchlist" />;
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

  const watchlistById = new Map<string, WatchlistMedia>();
  for (const page of watchlistQuery.data?.pages ?? []) {
    for (const item of page.items) {
      watchlistById.set(item.id, item);
    }
  }
  const items = [...watchlistById.values()].map(watchlistToMedia);
  const firstPage = watchlistQuery.data?.pages[0];
  const connected = firstPage?.connected ?? watchlistAccounts.length > 0;
  const isDisconnected =
    !watchlistQuery.isPending && !watchlistQuery.error && firstPage?.connected === false;
  const hasBrowseableItems =
    connected && (items.length > 0 || Boolean(deferredSearch) || watchlistQuery.isPending);
  const isEmpty =
    !isDisconnected &&
    !watchlistQuery.isPending &&
    !watchlistQuery.error &&
    items.length === 0 &&
    !deferredSearch;
  const isNoMatch =
    !isDisconnected &&
    !watchlistQuery.isPending &&
    !watchlistQuery.error &&
    items.length === 0 &&
    Boolean(deferredSearch);

  return (
    <div className="vault-app">
      <VaultDock
        left={
          <>
            <VaultTabs />
            {hasBrowseableItems && (
              <SortSelect
                value={sort}
                options={WATCHLIST_SORT_OPTIONS}
                sound={sound}
                onChange={(next) => void setSort(next)}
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

      {isDisconnected ? (
        <ConnectFlow
          sound={sound}
          capability="WATCHLIST"
          onConnected={() => refreshConnections()}
        />
      ) : isEmpty ? (
        <EmptyState message="Your Simkl Plan to Watch list is empty." />
      ) : isNoMatch ? (
        <EmptyState
          message="No matching titles."
          action={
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
          }
        />
      ) : (
        <MediaGrid
          items={items}
          isPending={watchlistQuery.isPending}
          hasNextPage={Boolean(watchlistQuery.hasNextPage)}
          isFetchingNextPage={watchlistQuery.isFetchingNextPage}
          isFetchNextPageError={watchlistQuery.isFetchNextPageError}
          onLoadMore={() => void watchlistQuery.fetchNextPage()}
          onFocusSearch={() => {
            setSearchOpen(true);
            searchRef.current?.focus();
          }}
          sound={sound}
          getCardArtworkProps={(media) => ({
            logoUrl: watchlistById.get(media.id)?.logoUrl,
            showTitleOverlay: true,
          })}
          renderStageFooter={(media) => {
            const watchlistItem = watchlistById.get(media.id);
            if (!watchlistItem) return null;
            if (watchlistItem.libraryMediaId != null) {
              return (
                <div className="flex w-full min-w-0 flex-col items-start gap-2">
                  <LibraryPlaybackBar
                    mediaId={watchlistItem.libraryMediaId}
                    connectionIds={EMPTY_IDS}
                  />
                  <WatchlistActionsBar item={watchlistItem} />
                </div>
              );
            }
            return <WatchlistActionsBar item={watchlistItem} />;
          }}
        />
      )}

      <ErrorToast
        message={visibleMessage}
        diagnostics={visibleMessage ? formatErrorDiagnostics(watchlistQuery.error) : null}
        onRetry={
          watchlistQuery.error
            ? () => {
                feedback(sound, "open");
                reset();
                void watchlistQuery.refetch();
              }
            : undefined
        }
        onDismiss={dismiss}
      />
    </div>
  );
}
