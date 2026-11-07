"use client";

import { RequestError } from "@/features/RequestError";
import { useMutation, useQuery } from "@tanstack/react-query";
import { api, unwrap } from "@/lib/client";
import { feedback } from "./feedback";
import { mediaKey, debridEntriesQuery } from "./queries";

function sizeLabel(bytes: number): string {
  const gib = bytes / 1024 ** 3;
  return gib >= 1 ? `${gib.toFixed(1)} GiB` : `${Math.round(bytes / 1024 ** 2)} MiB`;
}

export function DebridEntryPicker({ mediaId, sound }: { mediaId: string; sound: boolean }) {
  const entries = useQuery(debridEntriesQuery(mediaId));
  const sizes = useQuery({
    queryKey: [...mediaKey, "entry-sizes", mediaId],
    queryFn: async ({ signal }) => unwrap(await api.GET("/api/media/{media_id}/entry-sizes", {
      params: { path: { media_id: mediaId } }, signal,
    })),
    enabled: !!entries.data?.length,
    staleTime: 2 * 60_000,
    retry: false,
  });
  const play = useMutation({
    mutationFn: async (body: { entry_id: string; file_id?: number }) =>
      unwrap(await api.POST("/api/play", { body })),
  });
  const selectedEntry = play.variables?.entry_id;
  const measured = new Map(sizes.data?.map((item) => [item.entry_id, item.bytes]));
  const pick = (entry_id: string, file_id?: number) => {
    feedback(sound, "play");
    play.mutate({ entry_id, file_id });
  };
  return (
    <div className="trailer-entries" aria-label="Play a connected entry">
      {entries.isPending && <span role="status">Finding entries…</span>}
      {entries.error && <button className="entry-chip" onClick={() => entries.refetch()}>Retry entries</button>}
      {entries.data?.length === 0 && <span role="status">No connected entries</span>}
      {play.error && <RequestError className="trailer-status" error={play.error} />}
      {play.data?.status === "ready" && !play.data.launched &&
        <a className="entry-chip" href={play.data.playlist_url}>Download playlist</a>}
      {play.data?.status === "choose_file" && selectedEntry !== undefined && (
        <div className="entry-row" aria-label="Choose a video file">
          {play.data.files.map((file) => (
            <button className="entry-chip entry-file" key={file.id} disabled={play.isPending}
              onClick={() => pick(selectedEntry, file.id)}>
              {file.path.split("/").at(-1)} · {sizeLabel(file.bytes)}
            </button>
          ))}
        </div>
      )}
      <div className="entry-row">
        {entries.data?.map((entry, index) => {
          const bytes = measured.get(entry.id);
          const label = bytes != null ? sizeLabel(bytes) : entry.size_bytes ? `Total ${sizeLabel(entry.size_bytes)}` : null;
          const caption = [entry.video_resolution, label].filter(Boolean).join(" · ") || `Entry ${index + 1}`;
          const opening = play.isPending && play.variables?.entry_id === entry.id;
          return (
            <button className="entry-chip" key={entry.id} title={entry.name} aria-label={`Play ${entry.name}, ${caption}`}
              disabled={play.isPending} onClick={() => pick(entry.id)}>
              <svg viewBox="0 0 12 12" aria-hidden="true"><path d="M3 1.5v9l7-4.5z" /></svg>
              {opening ? "Opening…" : caption}
            </button>
          );
        })}
      </div>

    </div>
  );
}
