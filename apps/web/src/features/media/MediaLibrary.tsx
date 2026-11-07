"use client";

import { RequestError } from "@/features/RequestError";
import { useCallback, useDeferredValue, useEffect, useRef, useState } from "react";
import { useInfiniteQuery, useMutation, useQuery, useQueryClient } from "@tanstack/react-query";
import { Menu } from "@base-ui/react/menu";
import { Ellipsis } from "lucide-react";
import { api, requireSuccess, unwrap } from "@/lib/client";
import { feedback } from "./feedback";
import { MediaCard } from "./MediaCard";
import { mediaKey, currentSyncQuery, isRunning, PAGE_SIZE, syncKey, type Connection, type MediaSort } from "./queries";

function UnlinkedEntries({ busy }: { busy: boolean }) {
  const entries = useInfiniteQuery({
    queryKey: [...mediaKey, "unlinked-entries"],
    refetchInterval: busy ? 4000 : false,
    initialPageParam: 0,
    queryFn: async ({ pageParam, signal }) => unwrap(await api.GET("/api/entries/unlinked", {
      params: { query: { offset: pageParam, limit: PAGE_SIZE } }, signal,
    })),
    getNextPageParam: (last, _, offset) => last.length === PAGE_SIZE ? offset + PAGE_SIZE : undefined,
  });
  const { hasNextPage, isFetching, isFetchNextPageError, fetchNextPage } = entries;
  useEffect(() => {
    if (hasNextPage && !isFetching && !isFetchNextPageError) void fetchNextPage();
  }, [hasNextPage, isFetching, isFetchNextPageError, fetchNextPage]);
  return (
    <div className="mt-3 space-y-3">
      {entries.isPending && <p role="status" className="muted">Loading entries…</p>}
      {entries.error && <RequestError className="error" error={entries.error} />}
      {entries.data?.pages[0]?.length === 0 && <p className="muted">No unlinked entries.</p>}
      {[...new Map(entries.data?.pages.flat().map((entry) => [entry.id, entry])).values()].map((entry) => (
        <div className="rounded-lg border border-white/10 p-3" key={entry.id}>
          <p className="break-words">{entry.name}</p>
        </div>
      ))}

    </div>
  );
}

export function MediaLibrary({ connections, onDisconnected, onAddConnection }: {
  connections: Connection[];
  onDisconnected: () => void;
  onAddConnection: () => void;
}) {
  const [selected, setSelected] = useState(() => connections.map((connection) => connection.id));
  const account = connections.map((connection) => connection.username || connection.account_id).join(", ");
  const client = useQueryClient();
  const [sort, setSort] = useState<MediaSort>("recent");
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
    initialPageParam: 0,
    queryFn: async ({ pageParam, signal }) => unwrap(await api.GET("/api/media", {
      params: { query: { type: "movie", sort, search: deferredSearch, offset: pageParam, limit: PAGE_SIZE } }, signal,
    })),
    getNextPageParam: (last, _, offset) => last.length === PAGE_SIZE ? offset + PAGE_SIZE : undefined,
  });
  const { hasNextPage, isFetching, isFetchNextPageError, fetchNextPage } = mediaQuery;
  useEffect(() => {
    if (hasNextPage && !isFetching && !isFetchNextPageError) void fetchNextPage();
  }, [hasNextPage, isFetching, isFetchNextPageError, fetchNextPage]);
  const sync = useMutation({
    mutationFn: async (ids: string[]) => unwrap(await api.POST("/api/sync", {
      body: { connection_ids: ids },
    })),
    retry: false,
    onSuccess: (execution) => client.setQueryData(syncKey, execution),
    onSettled: () => { void client.invalidateQueries({ queryKey: syncKey }); },
  });
  const cancel = useMutation({
    mutationFn: async () => requireSuccess(await api.POST("/api/sync/cancel")),
    onSettled: () => { void client.invalidateQueries({ queryKey: syncKey }); },
  });
  const disconnect = useMutation({
    mutationFn: async (connection_id: string) => requireSuccess(await api.DELETE("/api/connections/{connection_id}", {
      params: { path: { connection_id } },
    })),
    onSuccess: onDisconnected,
  });

  function startSync() {
    if (selected.length) sync.mutate(selected);
  }
  const syncState = latest
    ? `${latest.run_id}:${latest.execution_status}:${latest.result}`
    : undefined;
  useEffect(() => {
    if (syncState) void client.invalidateQueries({ queryKey: mediaKey });
  }, [client, syncState]);

  const items = [...new Map(mediaQuery.data?.pages.flat().map((item) => [item.id, item])).values()];
  const previewOpen = items.some((media) => media.id === activePreview?.id);
  const empty = !mediaQuery.isPending && !mediaQuery.error && !items.length;
  const runProblem = latest?.execution_status === "FAILED" || latest?.execution_status === "TIMED_OUT" || latest?.execution_status === "TERMINATED"
    ? "Sync stopped before finishing. Check the Worker log, then sync again."
    : latest?.result === "completed_with_errors"
      ? "Some entries could not be processed. Sync again to retry them."
      : undefined;
  const problem = sync.error || cancel.error || disconnect.error || syncStatus.error || runProblem;

  return (
    <main className="media-library">
      <header className="shelf-toolbar">
        <h1 className="sr-only">Real Debrid Vault</h1>
        <select className="shelf-sort" aria-label="Sort media" value={sort}
          onChange={(event) => { setPreview({}); setSort(event.target.value === "title" ? "title" : "recent"); }}>
          <option value="recent">Recent</option>
          <option value="title">A–Z</option>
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
                    {busy && <Menu.Item className="shelf-menu-item" disabled={cancel.isPending}
                      onClick={() => cancel.mutate()}>Cancel sync</Menu.Item>}
                    <Menu.Item className="shelf-menu-item" onClick={() => setShowUnlinked(!showUnlinked)}>{showUnlinked ? "Hide unlinked entries" : "Show unlinked entries"}</Menu.Item>
                    <Menu.Item className="shelf-menu-item" onClick={() => { feedback(!sound, "open"); setSound(!sound); }}>{sound ? "Turn interface sounds off" : "Turn interface sounds on"}</Menu.Item>
                    {connections.length > 1 && connections.map((connection) => (
                      <Menu.CheckboxItem key={connection.id} className="shelf-menu-item" checked={selected.includes(connection.id)}
                        onCheckedChange={(checked) => setSelected((ids) => checked ? [...ids, connection.id] : ids.filter((id) => id !== connection.id))}>
                        <Menu.CheckboxItemIndicator>✓ </Menu.CheckboxItemIndicator>
                        Sync {connection.username || connection.account_id}
                      </Menu.CheckboxItem>
                    ))}
                    <Menu.Item className="shelf-menu-item" onClick={onAddConnection}>Connect another account</Menu.Item>
                    {connections.map((connection) => (
                      <Menu.Item key={connection.id} className="shelf-menu-item" disabled={disconnect.isPending}
                        onClick={() => disconnect.mutate(connection.id)}>
                        {connections.length === 1 ? "Disconnect" : `Disconnect ${connection.username || connection.account_id}`}
                      </Menu.Item>
                    ))}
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
