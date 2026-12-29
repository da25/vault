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
  { id: "vlc", label: "VLC" },
  { id: "iina", label: "IINA" },
  { id: "potplayer", label: "PotPlayer" },
  { id: "infuse", label: "Infuse" },
  { id: "vidhub", label: "VidHub" },
  { id: "outplayer", label: "Outplayer" },
  { id: "senplayer", label: "SenPlayer" },
  { id: "copy", label: "Copy URL" },
];

export const PLAYER_OPTION_GROUPS: readonly {
  readonly label: string;
  readonly options: readonly { readonly id: PlayerId; readonly label: string }[];
}[] = [
  {
    label: "Desktop",
    options: [
      { id: "vlc", label: "VLC" },
      { id: "iina", label: "IINA" },
      { id: "potplayer", label: "PotPlayer" },
    ],
  },
  {
    label: "Apple / Mobile",
    options: [
      { id: "infuse", label: "Infuse" },
      { id: "vidhub", label: "VidHub" },
      { id: "outplayer", label: "Outplayer" },
      { id: "senplayer", label: "SenPlayer" },
    ],
  },
  {
    label: "Other",
    options: [{ id: "copy", label: "Copy URL" }],
  },
];

const DEFAULT_PLAYER_ID: PlayerId = "vlc";
const PLAYER_STORAGE_KEY = "vault.player";
const SOUND_STORAGE_KEY = "vault.sound";
const HTTP_SCHEME_PATTERN = /^https?:\/\//;
const BYTES_PER_GB = 1_000_000_000;
const BYTES_PER_MB = 1_000_000;
const DOLBY_VISION_PATTERN = /\b(?:dovi|dolby[.\s-]?vision|dv)\b/i;
const HDR10_PLUS_PATTERN = /\bhdr10\+/i;
const HDR_PATTERN = /\bhdr(?:10)?\b/i;
const ATMOS_PATTERN = /\batmos\b/i;
const TRUEHD_PATTERN = /\btruehd\b/i;
const DTS_HD_PATTERN = /\bdts[.\s-]?hd\b/i;
const REMUX_PATTERN = /\bremux\b/i;

const VALID_PLAYER_IDS = new Set<string>(PLAYER_OPTIONS.map((o) => o.id));

export function isPlayerId(value: string): value is PlayerId {
  return VALID_PLAYER_IDS.has(value);
}

/** SSR-safe persisted player preference backed by usehooks-ts. */
export function usePlayerPreference() {
  return useLocalStorage<PlayerId>(PLAYER_STORAGE_KEY, DEFAULT_PLAYER_ID, {
    initializeWithValue: false,
    serializer: (value) => value,
    deserializer: (raw) => (isPlayerId(raw) ? raw : DEFAULT_PLAYER_ID),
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
      return `outplayer://${absolute.replace(HTTP_SCHEME_PATTERN, "")}`;
    case "potplayer":
      return `potplayer://${absolute}`;
    case "iina":
      return `iina://weblink?url=${encodeURIComponent(absolute)}`;
    case "copy":
      return absolute;
    case "vlc":
    default:
      return `vlc://${absolute}`;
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
  const gb = bytes / BYTES_PER_GB;
  if (gb >= 10) return `${gb.toFixed(1)} GB`;
  if (gb >= 1) return `${gb.toFixed(2)} GB`;
  return `${Math.round(bytes / BYTES_PER_MB)} MB`;
}

/** Extracts concise high-signal release badges (HDR/DV, audio, source) from a release name. */
export function extractReleaseBadges(name: string): string[] {
  const badges: string[] = [];
  if (DOLBY_VISION_PATTERN.test(name)) {
    badges.push("DV");
  } else if (HDR10_PLUS_PATTERN.test(name)) {
    badges.push("HDR10+");
  } else if (HDR_PATTERN.test(name)) {
    badges.push("HDR");
  }

  if (ATMOS_PATTERN.test(name)) {
    badges.push("Atmos");
  } else if (TRUEHD_PATTERN.test(name)) {
    badges.push("TrueHD");
  } else if (DTS_HD_PATTERN.test(name)) {
    badges.push("DTS-HD");
  }

  if (REMUX_PATTERN.test(name)) {
    badges.push("Remux");
  }
  return badges;
}
