import { useCallback, useEffect, useMemo, useRef, useState } from "react";
import { useMutation, useQueries, useQueryClient } from "@tanstack/react-query";
import { VaultError } from "@/lib/http";
import {
  cancelSync,
  getGetSyncQueryKey,
  getGetSyncQueryOptions,
  getListConnectionsQueryKey,
  getListMediaInfiniteQueryKey,
  getListSyncsQueryKey,
  useCreateSync,
  useListSyncs,
} from "@/lib/api/vault";
import type { CursorPageSync } from "@/lib/api/vault.schemas";
import type { SyncPhase } from "../components/VaultDock";
import { isSyncRunning, LATEST_SYNCS_PARAMS, type Sync } from "./queries";

function mergeSyncs(incoming: readonly Sync[], existing: readonly Sync[] = []): Sync[] {
  const byId = new Map<string, Sync>();
  for (const sync of incoming) {
    byId.set(sync.id, sync);
  }
  for (const sync of existing) {
    if (!byId.has(sync.id)) {
      byId.set(sync.id, sync);
    }
  }
  return [...byId.values()];
}

function hasVisibleChanges(sync: Sync | null): boolean {
  return Boolean(sync?.result && (sync.result.identified > 0 || sync.result.removed > 0));
}

function isErrorTerminal(sync: Sync | null): boolean {
  return sync?.status === "FAILED" || sync?.status === "TIMED_OUT" || sync?.status === "TERMINATED";
}

export interface SyncState {
  phase: SyncPhase;
  busy: boolean;
  runningConnectionIds: readonly string[];
  error: string | null;
  isStarting: boolean;
  startSync: (connectionIds: string[]) => void;
  stopSync: (connectionId?: string) => void;
  acknowledgeUpdates: () => void;
}

/**
 * Transport-agnostic reactive sync controller.
 *
 * Consumers observe declarative sync phase ("idle" | "syncing" | "ready") and invoke
 * startSync / stopSync / acknowledgeUpdates without coupling to the underlying update
 * mechanism (strongly consistent GET /api/syncs/{id} today, swappable to SSE/push later).
 */
export function useSyncState({
  shelfItemCount,
  onPullUpdates,
}: {
  shelfItemCount: number;
  onPullUpdates: () => void;
}): SyncState {
  const client = useQueryClient();
  const initialQuery = useListSyncs(LATEST_SYNCS_PARAMS, {
    query: {
      refetchOnWindowFocus: false,
      select: (page) => page.items,
    },
  });
  const baseSyncs = useMemo(() => initialQuery.data ?? [], [initialQuery.data]);

  // Track which sync IDs were started or observed running during this session so we only
  // surface "ready" updates for syncs that actually completed while the user was here.
  const [observedRunningIds, setObservedRunningIds] = useState<readonly string[]>([]);
  const [acknowledgedSyncId, setAcknowledgedSyncId] = useState<string | null>(null);

  const trackedIds = useMemo(() => {
    const ids = new Set<string>(observedRunningIds);
    for (const sync of baseSyncs) {
      if (isSyncRunning(sync)) {
        ids.add(sync.id);
      }
    }
    return [...ids];
  }, [baseSyncs, observedRunningIds]);

  const { data: trackedData, error: trackedError } = useQueries({
    queries: trackedIds.map((id) =>
      getGetSyncQueryOptions(id, {
        query: {
          refetchInterval: (query) => (isSyncRunning(query.state.data) ? 3_000 : false),
          refetchIntervalInBackground: false,
          refetchOnWindowFocus: true,
        },
      }),
    ),
    combine: (results) => ({
      data: results.map((q) => q.data),
      error: results.find((q) => q.error instanceof Error)?.error,
    }),
  });

  const effectiveSyncs = useMemo(() => {
    if (trackedIds.length === 0) return baseSyncs;
    const overrides = new Map<string, Sync>();
    trackedIds.forEach((id, index) => {
      const fresh = trackedData[index];
      if (fresh) overrides.set(id, fresh);
    });
    if (overrides.size === 0) return baseSyncs;
    const merged = baseSyncs.map((s) => overrides.get(s.id) ?? s);
    for (const [id, fresh] of overrides) {
      if (!merged.some((s) => s.id === id)) {
        merged.unshift(fresh);
      }
    }
    return merged;
  }, [baseSyncs, trackedIds, trackedData]);

  const runningSyncs = useMemo(() => effectiveSyncs.filter(isSyncRunning), [effectiveSyncs]);
  const runningByConnection = useMemo(
    () => new Map(runningSyncs.map((s) => [s.connectionId, s])),
    [runningSyncs],
  );
  const runningConnectionIds = useMemo(
    () => [...runningByConnection.keys()],
    [runningByConnection],
  );

  const latest = effectiveSyncs[0] ?? null;
  const busy = runningSyncs.length > 0;

  // Most recently completed sync that was actively observed running in this session.
  const newlyCompleted = useMemo(() => {
    if (busy || trackedIds.length === 0) return null;
    const trackedSet = new Set(trackedIds);
    return (
      effectiveSyncs.find(
        (s) => trackedSet.has(s.id) && !isSyncRunning(s) && s.id !== acknowledgedSyncId,
      ) ?? null
    );
  }, [busy, trackedIds, effectiveSyncs, acknowledgedSyncId]);

  // Side-effect-only reaction when a newly completed sync finishes on an empty shelf or fails.
  const handledCompletionIdRef = useRef<string | null>(null);
  useEffect(() => {
    if (!newlyCompleted || handledCompletionIdRef.current === newlyCompleted.id) return;
    handledCompletionIdRef.current = newlyCompleted.id;

    if (newlyCompleted.status === "FAILED") {
      void client.invalidateQueries({ queryKey: getListConnectionsQueryKey() });
    }
    if (shelfItemCount === 0 && newlyCompleted.status === "COMPLETED") {
      void client.invalidateQueries({ queryKey: getListMediaInfiniteQueryKey() });
    }
  }, [newlyCompleted, shelfItemCount, client]);

  const hasNewUpdates =
    !busy &&
    newlyCompleted !== null &&
    shelfItemCount > 0 &&
    hasVisibleChanges(newlyCompleted);

  const startMutation = useCreateSync({
    mutation: {
      retry: false,
      onSuccess: ({ items: started }) => {
        client.setQueryData<CursorPageSync>(getListSyncsQueryKey(LATEST_SYNCS_PARAMS), (prev) => ({
          nextCursor: prev?.nextCursor ?? null,
          items: mergeSyncs(started, prev?.items),
        }));
        for (const sync of started) {
          client.setQueryData(getGetSyncQueryKey(sync.id), sync);
        }
        setObservedRunningIds((prev) => [...new Set([...started.map((s) => s.id), ...prev])]);
      },
      onError: (err) => {
        if (err instanceof VaultError && err.status === 409) {
          void client.invalidateQueries({ queryKey: getListConnectionsQueryKey() });
        }
      },
    },
  });

  const cancelMutation = useMutation({
    mutationFn: async (ids: string[]) => Promise.all(ids.map((id) => cancelSync(id))),
    onSuccess: (canceled) => {
      client.setQueryData<CursorPageSync>(getListSyncsQueryKey(LATEST_SYNCS_PARAMS), (prev) => ({
        nextCursor: prev?.nextCursor ?? null,
        items: mergeSyncs(canceled, prev?.items),
      }));
      for (const sync of canceled) {
        client.setQueryData(getGetSyncQueryKey(sync.id), sync);
        void client.invalidateQueries({ queryKey: getGetSyncQueryKey(sync.id) });
      }
    },
  });

  const { mutate: triggerSync } = startMutation;
  const { mutate: cancelSyncs } = cancelMutation;

  const startSync = useCallback(
    (connectionIds: string[]) => {
      triggerSync({ data: { connectionIds } });
    },
    [triggerSync],
  );

  const stopSync = useCallback(
    (connectionId?: string) => {
      if (connectionId) {
        const target = runningByConnection.get(connectionId);
        if (target) cancelSyncs([target.id]);
      } else if (runningSyncs.length > 0) {
        cancelSyncs(runningSyncs.map((s) => s.id));
      }
    },
    [runningByConnection, runningSyncs, cancelSyncs],
  );

  const acknowledgeUpdates = useCallback(() => {
    if (newlyCompleted) {
      setAcknowledgedSyncId(newlyCompleted.id);
    }
    onPullUpdates();
  }, [newlyCompleted, onPullUpdates]);

  const phase: SyncPhase = busy ? "syncing" : hasNewUpdates ? "ready" : "idle";
  const runError = isErrorTerminal(latest) ? "Sync stopped before finishing." : null;
  const error =
    (startMutation.error instanceof Error ? startMutation.error.message : null) ??
    (cancelMutation.error instanceof Error ? cancelMutation.error.message : null) ??
    (initialQuery.error instanceof Error ? initialQuery.error.message : null) ??
    (trackedError instanceof Error ? trackedError.message : null) ??
    runError;

  return {
    phase,
    busy,
    runningConnectionIds,
    error,
    isStarting: startMutation.isPending,
    startSync,
    stopSync,
    acknowledgeUpdates,
  };
}
