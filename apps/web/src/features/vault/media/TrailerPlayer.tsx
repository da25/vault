"use client";

import { useRef, useState, type RefObject } from "react";
import { useMachine } from "@xstate/react";
import { setup } from "xstate";
import { Play, Volume2, VolumeX } from "lucide-react";
import { MediaController, MediaMuteButton } from "media-chrome/react";
import YoutubeVideo from "youtube-video-element/react";
import type YoutubeVideoElement from "youtube-video-element";

const TRAILER_LOAD_TIMEOUT_MS = 10_000;
const TRAILER_START_TIMEOUT_MS = 4_000;
const YOUTUBE_WATCH_BASE_URL = "https://www.youtube.com/watch?v=";
const BASE_YOUTUBE_CONFIG = {
  rel: 0,
  disablekb: 1,
  fs: 0,
  iv_load_policy: 3,
  cc_load_policy: 0,
} as const;

const trailerPlayerMachine = setup({
  types: {
    events: {} as
      | { type: "START" }
      | { type: "PLAYING" }
      | { type: "PLAY_BLOCKED" }
      | { type: "ERROR" },
  },
}).createMachine({
  id: "trailerPlayer",
  initial: "loading",
  states: {
    loading: {
      after: { [TRAILER_LOAD_TIMEOUT_MS]: "unavailable" },
      on: {
        START: "starting",
        PLAYING: "playing",
        ERROR: "unavailable",
      },
    },
    starting: {
      after: { [TRAILER_START_TIMEOUT_MS]: "retry" },
      on: {
        PLAYING: "playing",
        PLAY_BLOCKED: "retry",
        ERROR: "unavailable",
      },
    },
    playing: {
      on: {
        ERROR: "unavailable",
      },
    },
    retry: {
      on: {
        START: "starting",
        PLAYING: "playing",
        ERROR: "unavailable",
      },
    },
    unavailable: {},
  },
});

export function TrailerPlayer({
  videoId,
  title,
  positions,
}: {
  videoId: string;
  title: string;
  positions: RefObject<Map<string, number>>;
}) {
  const [snapshot, send] = useMachine(trailerPlayerMachine);
  const [initialStart] = useState<number>(() => Math.floor(positions.current.get(videoId) ?? 0));
  const mediaRef = useRef<YoutubeVideoElement | null>(null);
  const isPlaying = snapshot.matches("playing");

  const tryPlay = (el: YoutubeVideoElement) => {
    send({ type: "START" });
    const promise = el.play();
    if (promise && typeof promise.catch === "function") {
      void promise.catch(() => {
        send({ type: "PLAY_BLOCKED" });
      });
    }
  };

  const watchUrl = `${YOUTUBE_WATCH_BASE_URL}${encodeURIComponent(videoId)}${initialStart > 0 ? `&t=${initialStart}s` : ""}`;

  return (
    <>
      <MediaController
        className={`vault-media-controller${isPlaying ? " is-playing" : ""}`}
        aria-label={`${title} trailer`}
        gesturesDisabled
        noAutohide
      >
        <YoutubeVideo
          ref={mediaRef}
          slot="media"
          src={watchUrl}
          autoplay
          loop
          playsInline
          config={{
            origin: typeof window !== "undefined" ? window.location.origin : undefined,
            ...BASE_YOUTUBE_CONFIG,
            ...(initialStart > 0 ? { start: initialStart } : {}),
          }}
          className="vault-trailer-video"
          onLoadedMetadata={() => {
            const el = mediaRef.current;
            if (!el) return;
            tryPlay(el);
          }}
          onPlaying={() => send({ type: "PLAYING" })}
          onTimeUpdate={() => {
            const el = mediaRef.current;
            if (!el || !isPlaying) return;
            const seconds = el.currentTime;
            if (Number.isFinite(seconds) && seconds > 0) {
              positions.current.set(videoId, seconds);
            }
          }}
          onEnded={() => {
            positions.current.set(videoId, 0);
          }}
          onError={() => send({ type: "ERROR" })}
        />

        {isPlaying && (
          <div slot="top-chrome" className="vault-trailer-controls cinema-stage-chrome">
            <MediaMuteButton className="vault-media-btn" aria-label="Mute or unmute trailer">
              <Volume2 slot="high" size={14} aria-hidden="true" />
              <Volume2 slot="medium" size={14} aria-hidden="true" />
              <Volume2 slot="low" size={14} aria-hidden="true" />
              <VolumeX slot="off" size={14} aria-hidden="true" />
            </MediaMuteButton>
          </div>
        )}
      </MediaController>

      {snapshot.matches("retry") && (
        <button
          type="button"
          className="sym-pill vault-trailer-recovery"
          onClick={() => {
            if (mediaRef.current) tryPlay(mediaRef.current);
          }}
        >
          <Play size={12} fill="currentColor" aria-hidden="true" /> Play trailer
        </button>
      )}
      {snapshot.matches("unavailable") && (
        <a
          className="sym-pill vault-trailer-recovery"
          href={`${YOUTUBE_WATCH_BASE_URL}${encodeURIComponent(videoId)}`}
          target="_blank"
          rel="noreferrer"
        >
          Watch trailer on YouTube
        </a>
      )}
    </>
  );
}
