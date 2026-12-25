import { useEffect, useEffectEvent, useRef, useState } from "react";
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
import type { SyncPhase } from "../library/TopBarSyncControl";
import { isSyncRunning, LATEST_SYNCS_PARAMS, type Sync } from "./queries";

const SYNC_POLL_INTERVAL_MS = 3_000;
const ERROR_TERMINAL_STATUSES = new Set<Sync["status"]>(["FAILED", "TIMED_OUT", "TERMINATED"]);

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
  return sync !== null && ERROR_TERMINAL_STATUSES.has(sync.status);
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
  const baseSyncs = initialQuery.data ?? [];

  // Track which sync IDs were started or observed running during this session so we only
  // surface "ready" updates for syncs that actually completed while the user was here.
  const [observedRunningIds, setObservedRunningIds] = useState<readonly string[]>([]);
  const [acknowledgedSyncIds, setAcknowledgedSyncIds] = useState<ReadonlySet<string>>(
    () => new Set(),
  );

  const trackedIdSet = new Set<string>(observedRunningIds);
  for (const sync of baseSyncs) {
    if (isSyncRunning(sync)) {
      trackedIdSet.add(sync.id);
    }
  }
  const trackedIds = [...trackedIdSet];

  const { data: trackedData, error: trackedError } = useQueries({
    queries: trackedIds.map((id) =>
      getGetSyncQueryOptions(id, {
        query: {
          refetchInterval: (query) =>
            isSyncRunning(query.state.data) ? SYNC_POLL_INTERVAL_MS : false,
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

  const effectiveSyncs = (() => {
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
  })();

  const runningSyncs = effectiveSyncs.filter(isSyncRunning);
  const runningByConnection = new Map(runningSyncs.map((s) => [s.connectionId, s]));
  const runningConnectionIds = [...runningByConnection.keys()];

  const latest = effectiveSyncs[0] ?? null;
  const busy = runningSyncs.length > 0;

  // All completed syncs observed running in this session that have not yet been acknowledged.
  const unacknowledgedCompleted =
    busy || trackedIds.length === 0
      ? []
      : effectiveSyncs.filter(
          (s) => trackedIdSet.has(s.id) && !isSyncRunning(s) && !acknowledgedSyncIds.has(s.id),
        );

  // Side-effect-only reaction when newly completed syncs finish on an empty shelf or fail.
  const handledCompletionIdsRef = useRef(new Set<string>());
  const unacknowledgedKey = unacknowledgedCompleted.map((s) => `${s.id}:${s.status}`).join(",");
  const handleCompletedSyncs = useEffectEvent(() => {
    const unhandled = unacknowledgedCompleted.filter(
      (s) => !handledCompletionIdsRef.current.has(s.id),
    );
    if (unhandled.length === 0) return;
    for (const sync of unhandled) {
      handledCompletionIdsRef.current.add(sync.id);
    }

    if (unhandled.some((s) => s.status === "FAILED" || s.status === "COMPLETED")) {
      void client.invalidateQueries({ queryKey: getListConnectionsQueryKey() });
    }
    if (shelfItemCount === 0 && unhandled.some((s) => s.status === "COMPLETED")) {
      void client.invalidateQueries({ queryKey: getListMediaInfiniteQueryKey() });
    }
  });

  useEffect(() => {
    if (!unacknowledgedKey) return;
    handleCompletedSyncs();
  }, [unacknowledgedKey]);

  const hasNewUpdates =
    !busy && shelfItemCount > 0 && unacknowledgedCompleted.some(hasVisibleChanges);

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

  function startSync(connectionIds: string[]) {
    triggerSync({ data: { connectionIds } });
  }

  function stopSync(connectionId?: string) {
    if (connectionId) {
      const target = runningByConnection.get(connectionId);
      if (target) cancelSyncs([target.id]);
    } else if (runningSyncs.length > 0) {
      cancelSyncs(runningSyncs.map((s) => s.id));
    }
  }

  function acknowledgeUpdates() {
    if (unacknowledgedCompleted.length > 0) {
      setAcknowledgedSyncIds((prev) => {
        const next = new Set(prev);
        for (const sync of unacknowledgedCompleted) {
          next.add(sync.id);
        }
        return next;
      });
    }
    onPullUpdates();
  }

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
