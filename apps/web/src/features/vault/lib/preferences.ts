import { useLocalStorage } from "usehooks-ts";

export type PlayerId =
  | "iina"
  | "infuse"
  | "vlc"
  | "senplayer"
  | "vidhub"
  | "outplayer"
  | "potplayer"
  | "copy";

export const PLAYER_OPTIONS: readonly { readonly id: PlayerId; readonly label: string }[] = [
  { id: "iina", label: "IINA" },
  { id: "infuse", label: "Infuse" },
  { id: "vlc", label: "VLC" },
  { id: "senplayer", label: "SenPlayer" },
  { id: "vidhub", label: "VidHub" },
  { id: "outplayer", label: "Outplayer" },
  { id: "potplayer", label: "PotPlayer" },
  { id: "copy", label: "Copy URL" },
];

const PLAYER_STORAGE_KEY = "vault.player";
const SOUND_STORAGE_KEY = "vault.sound";

const VALID_PLAYER_IDS = new Set<string>(PLAYER_OPTIONS.map((o) => o.id));

export function isPlayerId(value: string): value is PlayerId {
  return VALID_PLAYER_IDS.has(value);
}

/** SSR-safe persisted player preference backed by usehooks-ts. */
export function usePlayerPreference() {
  return useLocalStorage<PlayerId>(PLAYER_STORAGE_KEY, "iina", {
    initializeWithValue: false,
    serializer: (value) => value,
    deserializer: (raw) => (isPlayerId(raw) ? raw : "iina"),
  });
}

/** SSR-safe persisted sound preference backed by usehooks-ts. */
export function useSoundPreference() {
  return useLocalStorage<boolean>(SOUND_STORAGE_KEY, true, {
    initializeWithValue: false,
    serializer: (value) => String(value),
    deserializer: (raw) => raw !== "false",
  });
}

export function absoluteStreamUrl(streamPath: string): string {
  return new URL(streamPath, window.location.origin).toString();
}

export function buildPlayerUri(player: PlayerId, streamPath: string): string {
  const absolute = absoluteStreamUrl(streamPath);
  switch (player) {
    case "infuse":
      return `infuse://x-callback-url/play?url=${encodeURIComponent(absolute)}`;
    case "senplayer":
      return `senplayer://x-callback-url/play?url=${encodeURIComponent(absolute)}`;
    case "vidhub":
      return `open-vidhub://x-callback-url/open?url=${encodeURIComponent(absolute)}`;
    case "outplayer":
      return `outplayer://${absolute.replace(/^https?:\/\//, "")}`;
    case "potplayer":
      return `potplayer://${absolute}`;
    case "vlc":
      return `vlc://${absolute}`;
    case "copy":
      return absolute;
    case "iina":
    default:
      return `iina://weblink?url=${encodeURIComponent(absolute)}`;
  }
}

export async function launchInPlayer(
  player: PlayerId,
  streamPath: string,
): Promise<"copied" | "launched"> {
  if (player === "copy") {
    const url = absoluteStreamUrl(streamPath);
    if (navigator.clipboard?.writeText) {
      await navigator.clipboard.writeText(url);
      return "copied";
    }
    window.prompt("Stream URL", url);
    return "copied";
  }
  window.location.assign(buildPlayerUri(player, streamPath));
  return "launched";
}

export function formatBytes(bytes: number): string {
  const gb = bytes / 1_000_000_000;
  if (gb >= 10) return `${gb.toFixed(1)} GB`;
  if (gb >= 1) return `${gb.toFixed(2)} GB`;
  return `${Math.round(bytes / 1_000_000)} MB`;
}

/** Extracts concise high-signal release badges (HDR/DV, audio, source) from a release name. */
export function extractReleaseBadges(name: string): string[] {
  const badges: string[] = [];
  if (/\b(?:dovi|dolby[.\s-]?vision|dv)\b/i.test(name)) {
    badges.push("DV");
  } else if (/\bhdr10\+/i.test(name)) {
    badges.push("HDR10+");
  } else if (/\bhdr(?:10)?\b/i.test(name)) {
    badges.push("HDR");
  }

  if (/\batmos\b/i.test(name)) {
    badges.push("Atmos");
  } else if (/\btruehd\b/i.test(name)) {
    badges.push("TrueHD");
  } else if (/\bdts[.\s-]?hd\b/i.test(name)) {
    badges.push("DTS-HD");
  }

  if (/\bremux\b/i.test(name)) {
    badges.push("Remux");
  }
  return badges;
}
