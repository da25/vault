import type { PlayerId } from "./preferences";

export function absoluteStreamUrl(streamPath: string): string {
  return new URL(streamPath, window.location.origin).toString();
}

export function buildPlayerUri(player: PlayerId, streamPath: string): string {
  const absolute = absoluteStreamUrl(streamPath);
  switch (player) {
    case "infuse":
      return `infuse://x-callback-url/play?url=${encodeURIComponent(absolute)}`;
    case "vidhub":
      return `open-vidhub://x-callback-url/open?url=${encodeURIComponent(absolute)}`;
    case "iina":
      return `iina://weblink?url=${encodeURIComponent(absolute)}`;
    case "vlc":
    default:
      return `vlc://${absolute}`;
  }
}

export function launchInPlayer(player: PlayerId, streamPath: string): void {
  window.location.assign(buildPlayerUri(player, streamPath));
}

export async function copyStreamUrl(streamPath: string): Promise<"copied" | "manual"> {
  const url = absoluteStreamUrl(streamPath);
  try {
    await navigator.clipboard.writeText(url);
    return "copied";
  } catch {
    window.prompt("Stream URL", url);
    return "manual";
  }
}
