"use client";

import { RequestError } from "@/features/RequestError";
import { useCallback, useDeferredValue, useEffect, useRef, useState } from "react";
import { useInfiniteQuery, useMutation, useQuery, useQueryClient } from "@tanstack/react-query";
import { Menu } from "@base-ui/react/menu";
import { Ellipsis } from "lucide-react";
import { api, logout, requireSuccess, unwrap } from "@/lib/client";
import { feedback } from "./feedback";
import { MediaCard } from "./MediaCard";
import {
  mediaKey,
  currentSyncQuery,
  isRunning,
  PAGE_SIZE,
  syncKey,
  type AppUser,
  type Connection,
  type MediaSort,
  type Sync,
} from "./queries";

function connectionLabel(connection: Connection): string {
  return connection.externalAccountId || connection.id;
}

function UnlinkedEntries({ busy }: { busy: boolean }) {
  const entries = useInfiniteQuery({
    queryKey: [...mediaKey, "unlinked-entries"],
    refetchInterval: busy ? 4000 : false,
    initialPageParam: undefined as string | undefined,
    queryFn: async ({ pageParam, signal }) => unwrap(await api.GET("/api/entries/unlinked", {
      params: { query: { cursor: pageParam, limit: PAGE_SIZE } }, signal,
    })),
    getNextPageParam: (last) => last.nextCursor ?? undefined,
  });
  const { hasNextPage, isFetching, isFetchNextPageError, fetchNextPage } = entries;
  useEffect(() => {
    if (hasNextPage && !isFetching && !isFetchNextPageError) void fetchNextPage();
  }, [hasNextPage, isFetching, isFetchNextPageError, fetchNextPage]);
  const allEntries = [...new Map((entries.data?.pages.flatMap((page) => page.items) ?? []).map((entry) => [entry.id, entry])).values()];
  return (
    <div className="mt-3 space-y-3">
      {entries.isPending && <p role="status" className="muted">Loading entries…</p>}
      {entries.error && <RequestError className="error" error={entries.error} />}
      {entries.data && allEntries.length === 0 && <p className="muted">No unlinked entries.</p>}
      {allEntries.map((entry) => (
        <div className="rounded-lg border border-white/10 p-3" key={entry.id}>
          <p className="break-words">{entry.name}</p>
        </div>
      ))}
    </div>
  );
}

export function MediaLibrary({ user, connections, onDisconnected, onSignedOut, onAddConnection }: {
  user: AppUser;
  connections: Connection[];
  onDisconnected: () => void;
  onSignedOut: () => void;
  onAddConnection: () => void;
}) {
  const [selected, setSelected] = useState(() => connections.map((connection) => connection.id));
  const account = user.displayName || user.email;
  const client = useQueryClient();
  const [sort, setSort] = useState<MediaSort>("RECENT");
  const [search, setSearch] = useState("");
  const [preview, setPreview] = useState<{
    active?: { id: string; trigger: HTMLButtonElement };
    closing?: string;
  }>({});
  const closePreview = useCallback(() => {
    setPreview((current) => current.active ? { closing: current.active.id } : current);
  }, []);
  const finishClosing = useCallback((id: string) => {
    setPreview((current) => current.closing === id ? { active: current.active } : current);
  }, []);
  const activePreview = preview.active;
  useEffect(() => {
    if (!activePreview) return;
    function dismiss(event: KeyboardEvent) {
      if (event.key !== "Escape" || event.defaultPrevented || document.querySelector('dialog[open], [role="menu"]')) return;
      event.preventDefault();
      activePreview?.trigger.focus({ preventScroll: true });
      closePreview();
    }
    window.addEventListener("keydown", dismiss);
    return () => window.removeEventListener("keydown", dismiss);
  }, [activePreview, closePreview]);
  const [sound, setSound] = useState(false);
  const searchField = useRef<HTMLInputElement>(null);
  useEffect(() => {
    const shortcut = (event: KeyboardEvent) => {
      if (event.key === "/" && !event.metaKey && !event.ctrlKey && !event.altKey &&
          !(event.target instanceof HTMLElement && event.target.closest("input, textarea, select, [contenteditable]")) &&
          !document.querySelector('dialog[open], [role="menu"]')) {
        event.preventDefault();
        searchField.current?.focus();
      }
    };
    window.addEventListener("keydown", shortcut);
    return () => {
      window.removeEventListener("keydown", shortcut);
    };
  }, []);
  const [showUnlinked, setShowUnlinked] = useState(false);
  const deferredSearch = useDeferredValue(search.trim());
  const syncStatus = useQuery(currentSyncQuery());
  const latest = syncStatus.data;
  const busy = isRunning(latest);
  const mediaQuery = useInfiniteQuery({
    queryKey: [...mediaKey, "list", sort, deferredSearch],
    refetchInterval: busy ? 4000 : false,
    initialPageParam: undefined as string | undefined,
    queryFn: async ({ pageParam, signal }) => unwrap(await api.GET("/api/media", {
      params: { query: { type: "movie", sort, search: deferredSearch, cursor: pageParam, limit: PAGE_SIZE } }, signal,
    })),
    getNextPageParam: (last) => last.nextCursor ?? undefined,
  });
  const { hasNextPage, isFetching, isFetchNextPageError, fetchNextPage } = mediaQuery;
  useEffect(() => {
    if (hasNextPage && !isFetching && !isFetchNextPageError) void fetchNextPage();
  }, [hasNextPage, isFetching, isFetchNextPageError, fetchNextPage]);
  const sync = useMutation({
    mutationFn: async (connectionIds: string[]) => unwrap(await api.POST("/api/sync", {
      body: { connectionIds },
    })),
    retry: false,
    onSuccess: (started) => {
      const optimistic: Sync = {
        runId: started.runId,
        status: "RUNNING",
        result: null,
      };
      client.setQueryData(syncKey, optimistic);
    },
    onSettled: () => { void client.invalidateQueries({ queryKey: syncKey }); },
  });
  const cancel = useMutation({
    mutationFn: async (runId: string) => requireSuccess(await api.POST("/api/sync/{runId}/cancel", {
      params: { path: { runId } },
    })),
    onSettled: () => { void client.invalidateQueries({ queryKey: syncKey }); },
  });
  const disconnect = useMutation({
    mutationFn: async (id: string) => requireSuccess(await api.DELETE("/api/connections/{id}", {
      params: { path: { id } },
    })),
    onSuccess: onDisconnected,
  });
  const signOut = useMutation({
    mutationFn: logout,
    onSuccess: onSignedOut,
  });

  function startSync() {
    if (selected.length) sync.mutate(selected);
  }
  const syncState = latest
    ? `${latest.runId}:${latest.status}:${JSON.stringify(latest.result ?? null)}`
    : undefined;
  useEffect(() => {
    if (syncState) void client.invalidateQueries({ queryKey: mediaKey });
  }, [client, syncState]);

  const items = [...new Map((mediaQuery.data?.pages.flatMap((page) => page.items) ?? []).map((item) => [item.id, item])).values()];
  const previewOpen = items.some((media) => media.id === activePreview?.id);
  const empty = !mediaQuery.isPending && !mediaQuery.error && !items.length;
  const runProblem =
    latest?.status === "FAILED" || latest?.status === "TIMED_OUT" || latest?.status === "TERMINATED"
      ? "Sync stopped before finishing. Check the Worker log, then sync again."
      : undefined;
  const problem = sync.error || cancel.error || disconnect.error || signOut.error || syncStatus.error || runProblem;

  return (
    <main className="media-library">
      <header className="shelf-toolbar">
        <h1 className="sr-only">Real Debrid Vault</h1>
        <select className="shelf-sort" aria-label="Sort media" value={sort}
          onChange={(event) => { setPreview({}); setSort(event.target.value === "TITLE" ? "TITLE" : "RECENT"); }}>
          <option value="RECENT">Recent</option>
          <option value="TITLE">A–Z</option>
        </select>
        <div className="shelf-tools">
          <input ref={searchField} className="shelf-search" aria-label="Search media" placeholder="Search" type="search"
            value={search} maxLength={150} onChange={(event) => { setPreview({}); setSearch(event.target.value); }} />
          <Menu.Root>
            <Menu.Trigger className="shelf-menu-trigger" aria-label="Library options" title="Library options">
              <Ellipsis size={18} aria-hidden="true" />
            </Menu.Trigger>
            <Menu.Portal>
              <Menu.Positioner align="end" sideOffset={6} className="shelf-menu-positioner">
                <Menu.Popup className="shelf-popover">
                  <Menu.Group>
                    {account && <Menu.GroupLabel className="shelf-account">{account}</Menu.GroupLabel>}
                    <Menu.Item className="shelf-menu-item" disabled={busy || sync.isPending || !selected.length} onClick={startSync}>Sync library</Menu.Item>
                    {busy && latest && <Menu.Item className="shelf-menu-item" disabled={cancel.isPending}
                      onClick={() => cancel.mutate(latest.runId)}>Cancel sync</Menu.Item>}
                    <Menu.Item className="shelf-menu-item" onClick={() => setShowUnlinked(!showUnlinked)}>{showUnlinked ? "Hide unlinked entries" : "Show unlinked entries"}</Menu.Item>
                    <Menu.Item className="shelf-menu-item" onClick={() => { feedback(!sound, "open"); setSound(!sound); }}>{sound ? "Turn interface sounds off" : "Turn interface sounds on"}</Menu.Item>
                    {connections.length > 1 && connections.map((connection) => (
                      <Menu.CheckboxItem key={connection.id} className="shelf-menu-item" checked={selected.includes(connection.id)}
                        onCheckedChange={(checked) => setSelected((ids) => checked ? [...ids, connection.id] : ids.filter((id) => id !== connection.id))}>
                        <Menu.CheckboxItemIndicator>✓ </Menu.CheckboxItemIndicator>
                        Sync {connectionLabel(connection)}
                      </Menu.CheckboxItem>
                    ))}
                    <Menu.Item className="shelf-menu-item" onClick={onAddConnection}>Connect another account</Menu.Item>
                    {connections.map((connection) => (
                      <Menu.Item key={connection.id} className="shelf-menu-item" disabled={disconnect.isPending}
                        onClick={() => disconnect.mutate(connection.id)}>
                        {connections.length === 1 ? "Disconnect" : `Disconnect ${connectionLabel(connection)}`}
                      </Menu.Item>
                    ))}
                    <Menu.Item className="shelf-menu-item" disabled={signOut.isPending} onClick={() => signOut.mutate()}>
                      Sign out
                    </Menu.Item>
                  </Menu.Group>
                </Menu.Popup>
              </Menu.Positioner>
            </Menu.Portal>
          </Menu.Root>
        </div>
        {busy && <div className="shelf-progress" role="status" aria-label="Syncing library" />}
      </header>
      {problem && <RequestError className="shelf-message error" error={problem} />}
      {showUnlinked && <section className="shelf-review" aria-label="Unlinked entries"><UnlinkedEntries busy={busy} /></section>}
      {mediaQuery.isPending && <p className="shelf-message" role="status">Loading library…</p>}
      {mediaQuery.error && <RequestError className="shelf-message error" error={mediaQuery.error}><button className="entry-chip" onClick={() => mediaQuery.refetch()}>Retry</button></RequestError>}
      {empty && <div className="shelf-empty">
        <p>{search ? "No media found." : busy ? "Finding media…" : "Your library is empty."}</p>
        {!search && !busy && <button className="entry-chip" disabled={sync.isPending || !selected.length} onClick={startSync}>Sync library</button>}
      </div>}
      <div className="shelf-grid" data-preview-open={previewOpen || undefined}>
        {items.map((media, index) => {
          const id = media.id;
          const phase = activePreview?.id === id ? "open" : preview.closing === id ? "closing" : undefined;
          return (
            <MediaCard key={id} media={media} eager={index < 3} phase={phase} sound={sound}
              onClose={closePreview} onExited={finishClosing} onSelect={(trigger) => {
                if (phase === "open") {
                  closePreview();
                } else {
                  feedback(sound, "open");
                  setPreview({ active: { id, trigger }, closing: activePreview?.id });
                }
              }} />
          );
        })}
      </div>
    </main>
  );
}
