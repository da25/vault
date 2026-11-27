export type PlayerHandler = "iina" | "infuse" | "vlc";

export const PLAYER_OPTIONS: { id: PlayerHandler; label: string }[] = [
  { id: "iina", label: "IINA" },
  { id: "infuse", label: "Infuse" },
  { id: "vlc", label: "VLC" },
];

const STORAGE_KEY = "vault.player";

export function readSavedPlayer(): PlayerHandler {
  if (typeof window === "undefined") return "iina";
  try {
    const saved = window.localStorage.getItem(STORAGE_KEY);
    return saved === "infuse" || saved === "vlc" ? saved : "iina";
  } catch {
    return "iina";
  }
}

export function savePlayer(player: PlayerHandler) {
  if (typeof window === "undefined") return;
  try {
    window.localStorage.setItem(STORAGE_KEY, player);
  } catch {
    // Ignore storage quota or private-mode restrictions.
  }
}

export function buildPlayerUri(player: PlayerHandler, streamPath: string): string {
  const absolute = new URL(streamPath, window.location.origin).toString();
  if (player === "infuse") {
    return `infuse://x-callback-url/play?url=${encodeURIComponent(absolute)}`;
  }
  if (player === "vlc") {
    return `vlc://${absolute}`;
  }
  return `iina://weblink?url=${encodeURIComponent(absolute)}`;
}

export function launchInPlayer(player: PlayerHandler, streamPath: string) {
  window.location.assign(buildPlayerUri(player, streamPath));
}
