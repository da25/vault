"use client";

import { useEffect, useRef, useState, type RefObject } from "react";
import { Play, Volume2, VolumeX } from "lucide-react";
import {
  MediaController,
  MediaMuteButton,
} from "media-chrome/react";
import YoutubeVideo from "youtube-video-element/react";
import type YoutubeVideoElement from "youtube-video-element";

type State = "loading" | "starting" | "playing" | "retry" | "unavailable";

export function TrailerPlayer({
  videoId,
  title,
  positions,
}: {
  videoId: string;
  title: string;
  positions: RefObject<Map<string, number>>;
}) {
  const [state, setState] = useState<State>("loading");
  const [initialStart] = useState<number>(() => Math.floor(positions.current.get(videoId) ?? 0));
  const mediaRef = useRef<YoutubeVideoElement | null>(null);
  const playingRef = useRef(false);

  useEffect(() => {
    playingRef.current = state === "playing";
  }, [state]);

  useEffect(() => {
    if (state !== "loading" && state !== "starting") return;
    const timeout = window.setTimeout(
      () => setState(state === "starting" ? "retry" : "unavailable"),
      state === "loading" ? 10_000 : 4_000,
    );
    return () => window.clearTimeout(timeout);
  }, [state]);

  const tryPlay = (el: YoutubeVideoElement) => {
    setState("starting");
    const promise = el.play();
    if (promise && typeof promise.catch === "function") {
      void promise.catch(() => {
        setState("retry");
      });
    }
  };

  const watchUrl = `https://www.youtube.com/watch?v=${encodeURIComponent(videoId)}${initialStart > 0 ? `&t=${initialStart}s` : ""}`;

  return (
    <>
      <MediaController
        className={`vault-media-controller${state === "playing" ? " is-playing" : ""}`}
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
            rel: 0,
            disablekb: 1,
            fs: 0,
            iv_load_policy: 3,
            cc_load_policy: 0,
            ...(initialStart > 0 ? { start: initialStart } : {}),
          }}
          className="vault-trailer-video"
          onLoadedMetadata={() => {
            const el = mediaRef.current;
            if (!el) return;
            tryPlay(el);
          }}
          onPlaying={() => setState("playing")}
          onTimeUpdate={() => {
            const el = mediaRef.current;
            if (!el || !playingRef.current) return;
            const seconds = el.currentTime;
            if (Number.isFinite(seconds) && seconds > 0) {
              positions.current.set(videoId, seconds);
            }
          }}
          onEnded={() => {
            positions.current.set(videoId, 0);
          }}
          onError={() => setState("unavailable")}
        />

        {state === "playing" && (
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

      {state === "retry" && (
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
      {state === "unavailable" && (
        <a
          className="sym-pill vault-trailer-recovery"
          href={`https://www.youtube.com/watch?v=${encodeURIComponent(videoId)}`}
          target="_blank"
          rel="noreferrer"
        >
          Watch trailer on YouTube
        </a>
      )}
    </>
  );
}
