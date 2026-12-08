import { useSyncExternalStore } from "react";

export type PlayerId = "iina" | "infuse" | "vlc" | "senplayer" | "vidhub" | "outplayer" | "potplayer" | "copy";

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
const PREFERENCE_CHANGE_EVENT = "vault:preference-change";

const VALID_PLAYER_IDS = new Set<string>(PLAYER_OPTIONS.map((o) => o.id));

function subscribePreferences(onStoreChange: () => void): () => void {
  if (typeof window === "undefined") return () => {};
  window.addEventListener("storage", onStoreChange);
  window.addEventListener(PREFERENCE_CHANGE_EVENT, onStoreChange);
  return () => {
    window.removeEventListener("storage", onStoreChange);
    window.removeEventListener(PREFERENCE_CHANGE_EVENT, onStoreChange);
  };
}

function notifyPreferenceChange() {
  if (typeof window !== "undefined") {
    window.dispatchEvent(new Event(PREFERENCE_CHANGE_EVENT));
  }
}

export function isPlayerId(value: string): value is PlayerId {
  return VALID_PLAYER_IDS.has(value);
}

export function readSavedPlayer(): PlayerId {
  if (typeof window === "undefined") return "iina";
  try {
    const saved = window.localStorage.getItem(PLAYER_STORAGE_KEY);
    return saved && isPlayerId(saved) ? saved : "iina";
  } catch {
    return "iina";
  }
}

export function savePlayer(player: PlayerId) {
  if (typeof window === "undefined") return;
  try {
    window.localStorage.setItem(PLAYER_STORAGE_KEY, player);
    notifyPreferenceChange();
  } catch {
    // Ignore storage quota or private-mode restrictions.
  }
}

export function useSavedPlayer(): PlayerId {
  return useSyncExternalStore(subscribePreferences, readSavedPlayer, () => "iina");
}

export function readSavedSound(): boolean {
  if (typeof window === "undefined") return true;
  try {
    return window.localStorage.getItem(SOUND_STORAGE_KEY) !== "false";
  } catch {
    return true;
  }
}

export function saveSound(enabled: boolean) {
  if (typeof window === "undefined") return;
  try {
    window.localStorage.setItem(SOUND_STORAGE_KEY, String(enabled));
    notifyPreferenceChange();
  } catch {
    // Ignore storage quota or private-mode restrictions.
  }
}

export function useSavedSound(): boolean {
  return useSyncExternalStore(subscribePreferences, readSavedSound, () => true);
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

export async function launchInPlayer(player: PlayerId, streamPath: string): Promise<"copied" | "launched"> {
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
