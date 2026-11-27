export type PlayerId = "iina" | "infuse" | "vlc";

export const PLAYER_OPTIONS: readonly { readonly id: PlayerId; readonly label: string }[] = [
  { id: "iina", label: "IINA" },
  { id: "infuse", label: "Infuse" },
  { id: "vlc", label: "VLC" },
];

const PLAYER_STORAGE_KEY = "vault.player";
const SOUND_STORAGE_KEY = "vault.sound";

export function isPlayerId(value: string): value is PlayerId {
  return value === "iina" || value === "infuse" || value === "vlc";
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
  } catch {
    // Ignore storage quota or private-mode restrictions.
  }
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
  } catch {
    // Ignore storage quota or private-mode restrictions.
  }
}

export function buildPlayerUri(player: PlayerId, streamPath: string): string {
  const absolute = new URL(streamPath, window.location.origin).toString();
  if (player === "infuse") {
    return `infuse://x-callback-url/play?url=${encodeURIComponent(absolute)}`;
  }
  if (player === "vlc") {
    return `vlc://${absolute}`;
  }
  return `iina://weblink?url=${encodeURIComponent(absolute)}`;
}

export function launchInPlayer(player: PlayerId, streamPath: string) {
  window.location.assign(buildPlayerUri(player, streamPath));
}

export function formatBytes(bytes: number): string {
  const gb = bytes / 1_000_000_000;
  if (gb >= 10) return `${gb.toFixed(1)} GB`;
  if (gb >= 1) return `${gb.toFixed(2)} GB`;
  return `${Math.round(bytes / 1_000_000)} MB`;
}
