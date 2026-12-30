import { useMutationState, useQueryClient } from "@tanstack/react-query";
import {
  getGetMediaQueryKey,
  getListConnectionsQueryKey,
  getListLibraryMoviesInfiniteQueryKey,
  useUpdateWatchStatus,
} from "@/lib/api/vault";
import type { MediaDetailWatchStatus, UpdateWatchStatusRequest } from "@/lib/api/vault.schemas";
import { feedback } from "./feedback";
import { reloadWatchlist } from "./watchlist";
import { requiresReconnect } from "./useWatchlistRefresh";

export function useWatchStatus(
  mediaId: string,
  status: MediaDetailWatchStatus,
  sound: boolean,
  onError?: (err: unknown) => void,
) {
  const client = useQueryClient();
  const mutationKey = ["watch-status", mediaId];
  const mutation = useUpdateWatchStatus({
    mutation: {
      mutationKey,
      onSuccess: async (_, { id }) => {
        await Promise.all([
          client.invalidateQueries({ queryKey: getGetMediaQueryKey(id) }),
          client.invalidateQueries({ queryKey: getListLibraryMoviesInfiniteQueryKey() }),
          reloadWatchlist(client),
        ]);
      },
      onError: (err) => {
        if (requiresReconnect(err)) {
          void client.invalidateQueries({ queryKey: getListConnectionsQueryKey() });
          void reloadWatchlist(client);
        }
        onError?.(err);
      },
    },
  });

  // The dock and hero can both control the same movie.
  const pending = useMutationState({
    filters: { mutationKey, status: "pending" },
    select: ({ state }) => (state.variables as Parameters<typeof mutation.mutate>[0]).data.status,
  }).at(-1);
  const current = pending ?? status;
  function toggle(next: UpdateWatchStatusRequest["status"]) {
    feedback(sound, next === "NONE" ? "close" : "open");
    mutation.mutate({ id: mediaId, data: { status: next } });
  }
  return {
    inWatchlist: current === "PLAN_TO_WATCH",
    watched: current === "WATCHED",
    isPending: pending !== undefined,
    toggle,
  };
}
