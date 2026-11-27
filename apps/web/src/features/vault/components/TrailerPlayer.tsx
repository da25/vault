"use client";

import { useEffect, useMemo, useRef, useState, type RefObject } from "react";
import { Play } from "lucide-react";
import YouTube, { type YouTubePlayer } from "react-youtube";

type State = "loading" | "starting" | "restarting" | "playing" | "retry" | "unavailable";

export function TrailerPlayer({ videoId, title, positions }: {
  videoId: string;
  title: string;
  positions: RefObject<Map<string, number>>;
}) {
  const [state, setState] = useState<State>("loading");
  const player = useRef<YouTubePlayer | null>(null);
  const playbackEpoch = useRef(0);

  const opts = useMemo(
    () => ({
      host: "https://www.youtube-nocookie.com",
      width: "100%",
      height: "100%",
      playerVars: {
        origin: typeof window !== "undefined" ? window.location.origin : "",
        autoplay: 1,
        controls: 0,
        loop: 1,
        playlist: videoId,
        playsinline: 1,
        disablekb: 1,
        fs: 0,
        rel: 0,
      },
    }),
    [videoId],
  );

  useEffect(() => () => { player.current = null; }, []);

  useEffect(() => {
    if (state !== "playing") return;
    let active = true;
    const target = player.current;
    if (!target) return;
    const timer = window.setInterval(() => {
      const epoch = playbackEpoch.current;
      void Promise.resolve(target.getCurrentTime()).then((seconds: number) => {
        if (active && epoch === playbackEpoch.current && Number.isFinite(seconds) && seconds >= 0) {
          positions.current.set(videoId, seconds);
        }
      }).catch(() => {});
    }, 1_000);
    return () => {
      active = false;
      window.clearInterval(timer);
    };
  }, [state, videoId, positions]);

  useEffect(() => {
    if (state !== "loading" && state !== "starting" && state !== "restarting") return;
    const timeout = window.setTimeout(
      () => setState(state === "starting" ? "retry" : "unavailable"),
      state === "loading" ? 10_000 : 4_000,
    );
    return () => window.clearTimeout(timeout);
  }, [state]);

  function start(target: YouTubePlayer, retry = false) {
    setState(retry ? "restarting" : "starting");
    void Promise.resolve(target.unMute()).catch(() => {});
    void Promise.resolve(target.playVideo()).catch(() => setState(retry ? "unavailable" : "retry"));
  }

  return (
    <>
      <YouTube
        videoId={videoId}
        title={`${title} trailer`}
        className={`vault-trailer-frame${state === "playing" ? " is-playing" : ""}`}
        opts={opts}
        onReady={({ target }) => {
          player.current = target;
          void Promise.resolve(target.getIframe()).then((frame: HTMLIFrameElement) => {
            frame.tabIndex = -1;
          }).catch(() => {});
          const saved = positions.current.get(videoId) ?? 0;
          void Promise.resolve(target.seekTo(saved, true)).then(() => {
            if (player.current === target) start(target);
          }).catch(() => {
            if (player.current === target) start(target);
          });
        }}
        onPlay={() => setState("playing")}
        onEnd={() => {
          playbackEpoch.current += 1;
          positions.current.set(videoId, 0);
          setState("restarting");
        }}
        onError={() => setState("unavailable")}
      />
      {state === "retry" && (
        <button type="button" className="sym-pill vault-trailer-recovery"
          onClick={() => { if (player.current) start(player.current, true); }}>
          <Play size={12} fill="currentColor" aria-hidden="true" /> Play trailer
        </button>
      )}
      {state === "unavailable" && (
        <a className="sym-pill vault-trailer-recovery"
          href={`https://www.youtube.com/watch?v=${encodeURIComponent(videoId)}`}
          target="_blank" rel="noreferrer">Watch trailer on YouTube</a>
      )}
    </>
  );
}
