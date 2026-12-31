import { refreshMovieDetails } from "./queries";
import { useEffect } from "react";
import { usePathname } from "next/navigation";
import { useMutation, useQueryClient } from "@tanstack/react-query";
import {
  getListConnectionsQueryKey,
  getListLibraryMoviesInfiniteQueryKey,
  refreshWatchlist,
} from "@/lib/api/vault";
import { VaultError } from "@/lib/http";
import { reconcileWatchlist, reloadWatchlist } from "./watchlist";
import type { ConnectedAccount } from "./useVaultConnections";

export function requiresReconnect(error: unknown) {
  return (
    error instanceof VaultError &&
    error.problemType === "urn:media-library:connection-reauthorization-required"
  );
}

export function useWatchlistRefresh(account?: ConnectedAccount) {
  const pathname = usePathname();
  const client = useQueryClient();
  const id = account?.id;
  const reconnect = account?.status === "REAUTHORIZATION_REQUIRED";
  const { mutate, isPending, error } = useMutation({
    mutationKey: ["watchlist-refresh", id],
    mutationFn: (force: boolean) => refreshWatchlist({ force }),
    retry: false,
    onSuccess: async (snapshot) => {
      const key = ["watchlist-revision", id];
      const changed = client.getQueryData(key) !== snapshot.revision;
      if (changed) client.setQueryData(key, snapshot.revision);
      await Promise.all([
        reconcileWatchlist(client, snapshot),
        changed && refreshMovieDetails(client),
        changed && client.invalidateQueries({ queryKey: getListLibraryMoviesInfiniteQueryKey() }),
      ]);
    },
    onError: (reason) => {
      if (requiresReconnect(reason)) {
        void client.invalidateQueries({ queryKey: getListConnectionsQueryKey() });
        void reloadWatchlist(client);
      }
    },
  });

  useEffect(() => {
    if (!id || reconnect || (pathname !== "/watchlist" && pathname !== "/library")) return;
    const check = () => {
      if (document.visibilityState === "visible") mutate(false);
    };
    check();
    document.addEventListener("visibilitychange", check);
    return () => document.removeEventListener("visibilitychange", check);
  }, [id, reconnect, pathname, mutate]);

  const needsReconnect = reconnect || requiresReconnect(error);
  return {
    enabled: Boolean(id),
    reconnect: needsReconnect,
    isPending,
    error,
    refresh: () => mutate(true),
  };
}
