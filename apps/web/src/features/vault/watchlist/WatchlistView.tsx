"use client";

import { useDeferredValue, useRef, useState } from "react";
import { useRouter } from "next/navigation";
import { ArrowDownAZ, CalendarArrowDown, ClockArrowDown } from "lucide-react";
import { parseAsString, parseAsStringLiteral, useQueryState } from "nuqs";
import { VaultError, formatErrorDiagnostics } from "@/lib/http";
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
import { WatchStatusToggles } from "../media/WatchStatusToggles";
import { DockRightControls } from "../shell/DockRightControls";
import { SearchPill, SortSelect, VaultDock, type SortOption } from "../shell/ShelfControls";
import { useVaultShell } from "../shell/VaultShellContext";
import { EmptyState } from "../ui/EmptyState";
import { ErrorToast } from "../ui/ErrorToast";
import { GateStatus } from "../ui/GateStatus";
import { VaultPageTransition } from "../ui/VaultViewTransition";

const WATCHLIST_SORT_OPTIONS: readonly SortOption<WatchlistSort>[] = [
  { value: "RELEASED", label: "Recently released", icon: CalendarArrowDown },
  { value: "RECENT", label: "Recently added", icon: ClockArrowDown },
  { value: "TITLE", label: "A–Z", icon: ArrowDownAZ },
];
const WATCHLIST_SORT_VALUES = ["RELEASED", "RECENT", "TITLE"] as const;

/** `/watchlist` route view: mounts ONLY Simkl watchlist hooks. Zero Library/Sync overhead. */
export function WatchlistView() {
  const router = useRouter();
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
  const [watchError, setWatchError] = useState<{ error: unknown; count: number } | null>(null);

  const watchlistQuery = useWatchlistInfinite({
    sort,
    search: deferredSearch,
    enabled: true,
  });

  const activeError = watchError?.error ?? watchlistQuery.error;
  const rawError =
    (watchError?.error instanceof Error ? watchError.error.message : null) ??
    signOutError ??
    (watchlistQuery.error instanceof Error ? watchlistQuery.error.message : null);
  const needsSimklAccounts =
    watchError?.error instanceof VaultError &&
    (watchError.error.status === 403 || watchError.error.status === 409);
  const { visibleMessage, dismiss, reset } = useDismissibleError(
    rawError,
    watchlistQuery.errorUpdatedAt + (watchError?.count ?? 0),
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
      watchlistById.set(item.mediaId, item);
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
  const isEmptyError =
    !isDisconnected &&
    !watchlistQuery.isPending &&
    Boolean(watchlistQuery.error) &&
    items.length === 0;
  const filterKey = `${sort}:${deferredSearch}`;

  return (
    <div className="vault-app">
      <VaultDock
        left={
          hasBrowseableItems ? (
            <SortSelect
              value={sort}
              options={WATCHLIST_SORT_OPTIONS}
              sound={sound}
              onChange={(next) => void setSort(next)}
            />
          ) : null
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
          ) : isEmptyError ? (
            <EmptyState
              message={
                watchlistQuery.error instanceof Error
                  ? watchlistQuery.error.message
                  : "Could not load watchlist."
              }
              action={
                <button
                  type="button"
                  className="sym-pill"
                  onClick={() => {
                    feedback(sound, "open");
                    reset();
                    void watchlistQuery.refetch();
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
              isPending={watchlistQuery.isPending}
              hasNextPage={Boolean(watchlistQuery.hasNextPage)}
              isFetchingNextPage={watchlistQuery.isFetchingNextPage}
              isFetchNextPageError={watchlistQuery.isFetchNextPageError}
              onLoadMore={() => void watchlistQuery.fetchNextPage()}
              sound={sound}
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
            ? () => router.push("/accounts")
            : watchlistQuery.error
              ? () => {
                  feedback(sound, "open");
                  reset();
                  void watchlistQuery.refetch();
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
