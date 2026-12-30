import { useCallback, useMemo } from "react";
import { useQueryClient } from "@tanstack/react-query";
import {
  getListConnectionsQueryKey,
  getListLibraryMoviesInfiniteQueryKey,
  getListSyncsQueryKey,
  useListConnections,
  useListProviders,
} from "@/lib/api/vault";
import { recordSyncs } from "./syncCompletion";
import {
  movieDetails,
  libraryCopiesKey,
  type Connection,
  type Provider,
  type Sync,
} from "./queries";

const CONNECTIONS_STALE_TIME_MS = 60_000;
const PROVIDERS_STALE_TIME_MS = 5 * 60_000;

export interface ConnectedAccount {
  id: string;
  provider: Provider["id"];
  providerLabel: string;
  logoUrl?: string;
  accountName: string;
  status: Connection["status"];
  lastSyncedAt?: string | null;
  accountUrl?: string | null;
}

function toConnectedAccount(
  connection: Connection,
  providersById: Map<Provider["id"], Provider>,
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
    accountUrl: connection.accountUrl,
  };
}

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

  const derived = useMemo(() => {
    const activeConnections = connections.data ?? [];
    const providerList = providers.data ?? [];
    const providersById = new Map(providerList.map((p) => [p.id, p]));

    const allAccounts = activeConnections.map((c) => toConnectedAccount(c, providersById));
    const debridAccounts = allAccounts.filter((account) =>
      providersById.get(account.provider)?.capabilities.includes("INVENTORY"),
    );
    const watchlistAccount = allAccounts.find((account) =>
      providersById.get(account.provider)?.capabilities.includes("WATCHLIST"),
    );

    return {
      providers: providerList,
      providersById,
      allAccounts,
      debridAccounts,
      watchlistAccount,
    };
  }, [connections.data, providers.data]);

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
