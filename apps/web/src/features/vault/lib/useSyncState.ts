import { useEffect, useEffectEvent, useRef, useState } from "react";
import { useMutation, useQueries, useQueryClient } from "@tanstack/react-query";
import {
  cancelSync,
  getGetSyncQueryOptions,
  getListConnectionsQueryKey,
  getListSyncsQueryKey,
  useCreateSync,
  useListSyncs,
} from "@/lib/api/vault";
import type { SyncPhase } from "../library/TopBarSyncControl";
import { isSyncActive, LATEST_SYNCS_PARAMS, type Sync } from "./queries";
import { mergeSyncs, offersLibraryUpdate, reconcileSync, recordSyncs } from "./syncCompletion";

const SYNC_POLL_INTERVAL_MS = 3_000;
const ERROR_TERMINAL_STATUSES = new Set<Sync["status"]>(["FAILED", "TIMED_OUT", "TERMINATED"]);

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
 * mechanism (strongly consistent GET /api/syncs/{id}?connectionId=… today, swappable to SSE/push later).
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
  const [observedRuns, setObservedRuns] = useState<readonly Sync[]>([]);
  const [hasNewUpdates, setHasNewUpdates] = useState(false);

  // Remember observed runs even if a history refresh or cancellation changes their list status.
  const trackedRuns = mergeSyncs(observedRuns, baseSyncs.filter(isSyncActive));
  if (trackedRuns.length > observedRuns.length) {
    setObservedRuns(trackedRuns);
  }
  const trackedIdSet = new Set(trackedRuns.map((sync) => sync.id));

  const { data: trackedData, error: trackedError } = useQueries({
    queries: trackedRuns.map(({ id, connectionId }) =>
      getGetSyncQueryOptions(
        id,
        { connectionId },
        {
          query: {
            refetchInterval: (query) =>
              isSyncActive(query.state.data) ? SYNC_POLL_INTERVAL_MS : false,
            refetchIntervalInBackground: false,
            refetchOnWindowFocus: (query) => !query.state.data || isSyncActive(query.state.data),
          },
        },
      ),
    ),
    combine: (results) => ({
      data: results.map((q) => q.data),
      error: results.find((q) => q.error instanceof Error)?.error,
    }),
  });

  // Keep every observed run visible while a refreshed history page or a poll is pending.
  const effectiveSyncs = mergeSyncs(
    trackedRuns.map((sync, index) => trackedData[index] ?? sync),
    baseSyncs,
  );

  const runningSyncs = effectiveSyncs.filter(isSyncActive);
  const runningByConnection = new Map(runningSyncs.map((s) => [s.connectionId, s]));
  const runningConnectionIds = [...runningByConnection.keys()];

  const latest = effectiveSyncs[0] ?? null;
  const busy = runningSyncs.length > 0;

  // Decide once, before an empty shelf refills. Refetching must not create a second update prompt.
  const finished = effectiveSyncs.filter((s) => trackedIdSet.has(s.id) && !isSyncActive(s));
  const handledCompletionIdsRef = useRef(new Set<string>());
  const finishedKey = finished.map((s) => s.id).join(",");
  const handleCompletedSyncs = useEffectEvent(() => {
    const unhandled = finished.filter((s) => !handledCompletionIdsRef.current.has(s.id));
    if (unhandled.length === 0) return;
    for (const sync of unhandled) {
      handledCompletionIdsRef.current.add(sync.id);
    }
    recordSyncs(client, unhandled);
    setObservedRuns([]);
    const waitForPull = offersLibraryUpdate(unhandled, shelfItemCount);
    setHasNewUpdates(waitForPull);
    void reconcileSync(client, waitForPull);
  });

  useEffect(() => {
    if (!busy && finishedKey) handleCompletedSyncs();
  }, [busy, finishedKey]);

  const startMutation = useCreateSync({
    mutation: {
      retry: false,
      onSuccess: ({ items: started, failures }) => {
        if (failures.some((failure) => failure.reason === "REAUTHORIZATION_REQUIRED")) {
          void client.invalidateQueries({ queryKey: getListConnectionsQueryKey() });
        }
        if (failures.some((failure) => failure.reason === "UNCONFIRMED")) {
          void client.invalidateQueries({ queryKey: getListSyncsQueryKey() });
        }
        if (!started.length) return;
        recordSyncs(client, started);
        setObservedRuns((prev) => mergeSyncs(started, prev));
      },
    },
  });

  const cancelMutation = useMutation({
    mutationFn: async (runs: Sync[]) =>
      Promise.all(runs.map(({ id, connectionId }) => cancelSync(id, { connectionId }))),
    onSuccess: (canceled) => {
      recordSyncs(client, canceled);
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
      if (target) cancelSyncs([target]);
    } else if (runningSyncs.length > 0) {
      cancelSyncs(runningSyncs);
    }
  }

  function acknowledgeUpdates() {
    setHasNewUpdates(false);
    onPullUpdates();
  }

  const phase: SyncPhase = busy ? "syncing" : hasNewUpdates ? "ready" : "idle";
  const runError = isErrorTerminal(latest) ? "Sync stopped before finishing." : null;
  const failures = startMutation.data?.failures ?? [];
  const submissionError = [
    failures.some((f) => f.reason === "REAUTHORIZATION_REQUIRED") &&
      "Reconnect the affected accounts before syncing.",
    failures.some((f) => f.reason === "UNCONFIRMED") &&
      "Some sync requests could not be confirmed. Check their status before retrying.",
  ]
    .filter(Boolean)
    .join(" ");
  const error =
    (startMutation.error instanceof Error ? startMutation.error.message : null) ??
    (cancelMutation.error instanceof Error ? cancelMutation.error.message : null) ??
    (initialQuery.error instanceof Error ? initialQuery.error.message : null) ??
    (trackedError instanceof Error ? trackedError.message : null) ??
    (submissionError || runError);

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
