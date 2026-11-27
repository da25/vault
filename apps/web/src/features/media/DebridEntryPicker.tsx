"use client";

import { RequestError } from "@/features/RequestError";
import { useMutation, useQuery } from "@tanstack/react-query";
import { Play } from "lucide-react";
import { api, unwrap } from "@/lib/client";
import { feedback } from "./feedback";
import { PillScroller } from "./PillScroller";
import { launchInPlayer, type PlayerHandler } from "./players";
import { debridEntriesQuery } from "./queries";

function sizeLabel(bytes: number): string {
  const gb = bytes / 1_000_000_000;
  if (gb >= 10) return `${gb.toFixed(1)} GB`;
  if (gb >= 1) return `${gb.toFixed(2)} GB`;
  return `${Math.round(bytes / 1_000_000)} MB`;
}

export function DebridEntryPicker({
  mediaId,
  sound,
  player,
  onHoverControlsChange,
}: {
  mediaId: string;
  sound: boolean;
  player: PlayerHandler;
  onHoverControlsChange?: (hovering: boolean) => void;
}) {
  const entries = useQuery(debridEntriesQuery(mediaId));
  const play = useMutation({
    mutationFn: async (entryId: string) =>
      unwrap(await api.POST("/api/playback", { body: { entryId } })),
    onSuccess: (result) => {
      launchInPlayer(player, result.streamUrl);
    },
  });

  const pick = (entryId: string) => {
    feedback(sound, "play");
    play.mutate(entryId);
  };

  const list = entries.data ?? [];

  return (
    <div
      className="cinema-bottom-bar cinema-stage-chrome"
      aria-label="Play a connected entry"
      onPointerEnter={() => onHoverControlsChange?.(true)}
      onPointerLeave={() => onHoverControlsChange?.(false)}
    >
      {entries.error && (
        <button type="button" className="sym-pill" onClick={() => entries.refetch()}>
          Retry
        </button>
      )}
      {play.error && <RequestError className="trailer-status" error={play.error} />}
      {list.length > 0 && (
        <PillScroller label="Available copies" itemCount={list.length} className="w-full">
          {list.map((entry, index) => {
            const size = entry.sizeBytes > 0 ? sizeLabel(entry.sizeBytes) : null;
            const opening = play.isPending && play.variables === entry.id;
            return (
              <button
                key={entry.id}
                type="button"
                className={index === 0 ? "sym-play-primary" : "sym-pill"}
                title={entry.name}
                aria-label={`Play ${entry.name}`}
                disabled={play.isPending}
                onClick={() => pick(entry.id)}
              >
                <Play size={12} fill="currentColor" aria-hidden="true" />
                {opening ? (
                  <span>…</span>
                ) : (
                  <>
                    {entry.videoResolution && <span>{entry.videoResolution}</span>}
                    {size && <span className={index === 0 ? "text-black/55" : "text-white/55"}>{size}</span>}
                    {!entry.videoResolution && !size && <span>{index + 1}</span>}
                  </>
                )}
              </button>
            );
          })}
        </PillScroller>
      )}
    </div>
  );
}
