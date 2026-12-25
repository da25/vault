import { useCallback, useMemo } from "react";
import { useQueryClient } from "@tanstack/react-query";
import {
  getGetSyncQueryKey,
  getListConnectionsQueryKey,
  getListMediaInfiniteQueryKey,
  getListSyncsQueryKey,
  useListConnections,
  useListProviders,
} from "@/lib/api/vault";
import type { CursorPageSync } from "@/lib/api/vault.schemas";
import { LATEST_SYNCS_PARAMS, type Connection, type Provider, type Sync } from "./queries";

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
    const debridAccounts = activeConnections
      .filter(
        (c) =>
          providersById.get(c.provider)?.capabilities.includes("INVENTORY") ??
          c.provider === "real_debrid",
      )
      .map((c) => toConnectedAccount(c, providersById));
    const watchlistAccounts = activeConnections
      .filter(
        (c) =>
          providersById.get(c.provider)?.capabilities.includes("WATCHLIST") ??
          c.provider === "simkl",
      )
      .map((c) => toConnectedAccount(c, providersById));

    return {
      providers: providerList,
      providersById,
      allAccounts,
      debridAccounts,
      watchlistAccounts,
    };
  }, [connections.data, providers.data]);

  const refreshConnections = useCallback(
    (startedSyncs?: Sync[]) => {
      client.removeQueries({ queryKey: getListMediaInfiniteQueryKey() });
      void client.invalidateQueries({ queryKey: ["watchlist"] });
      if (startedSyncs && startedSyncs.length > 0) {
        client.setQueryData<CursorPageSync>(getListSyncsQueryKey(LATEST_SYNCS_PARAMS), {
          items: startedSyncs,
          nextCursor: null,
        });
        for (const sync of startedSyncs) {
          client.setQueryData(getGetSyncQueryKey(sync.id), sync);
        }
      } else {
        client.removeQueries({ queryKey: getListSyncsQueryKey() });
      }
      return client.invalidateQueries({ queryKey: getListConnectionsQueryKey() });
    },
    [client],
  );

  return {
    ...derived,
    isPending: connections.isPending,
    error: connections.error,
    refetch: () => void connections.refetch(),
    refreshConnections,
  };
}
