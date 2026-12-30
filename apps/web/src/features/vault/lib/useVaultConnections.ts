import { useCallback, useMemo } from "react";
import { useQueryClient } from "@tanstack/react-query";
import {
  getListConnectionsQueryKey,
  getListLibraryMoviesInfiniteQueryKey,
  getListSyncsQueryKey,
  useListConnections,
  useListProviders,
} from "@/lib/api/vault";
import { linkedAccounts } from "./linkedAccounts";
import { recordSyncs } from "./syncCompletion";
import { movieDetails, libraryCopiesKey, type Sync } from "./queries";

const CONNECTIONS_STALE_TIME_MS = 60_000;
const PROVIDERS_STALE_TIME_MS = 5 * 60_000;

export type { ConnectedAccount } from "./linkedAccounts";

/** Single source of truth for connected accounts, provider metadata, capability filtering, and cache refresh. */
export function useVaultConnections(enabled = true) {
  const client = useQueryClient();

  const connections = useListConnections({
    query: {
      enabled,
      staleTime: CONNECTIONS_STALE_TIME_MS,
      select: (res) => res.items,
    },
  });

  const providers = useListProviders({
    query: {
      enabled,
      staleTime: PROVIDERS_STALE_TIME_MS,
      select: (res) => res.items,
    },
  });

  const derived = useMemo(
    () => linkedAccounts(connections.data ?? [], providers.data ?? []),
    [connections.data, providers.data],
  );

  const refreshConnections = useCallback(
    (startedSyncs?: Sync[]) => {
      client.removeQueries({ queryKey: getListLibraryMoviesInfiniteQueryKey() });
      client.removeQueries({ queryKey: libraryCopiesKey });
      client.removeQueries(movieDetails);
      client.removeQueries({ queryKey: ["watchlist-details"] });
      void client.resetQueries({ queryKey: ["watchlist"] });
      if (startedSyncs && startedSyncs.length > 0) {
        recordSyncs(client, startedSyncs);
      } else {
        client.removeQueries({ queryKey: getListSyncsQueryKey() });
      }
      return client.invalidateQueries({ queryKey: getListConnectionsQueryKey() });
    },
    [client],
  );

  return {
    ...derived,
    isPending: connections.isPending || providers.isPending,
    error: connections.error ?? providers.error,
    refetch: () => void Promise.all([connections.refetch(), providers.refetch()]),
    refreshConnections,
  };
}
