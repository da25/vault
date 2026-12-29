const HANDOFF_TTL_MS = 8_000;

export interface TrailerHandoff {
  mediaId: string;
  videoId: string;
  currentTime: number;
  muted: boolean;
}

interface StoredHandoff extends TrailerHandoff {
  capturedAt: number;
}

let pending: StoredHandoff | null = null;

/** Records live TrailerStage playback state right before navigating to `/media/[id]`. */
export function setTrailerHandoff(handoff: TrailerHandoff): void {
  pending = { ...handoff, capturedAt: Date.now() };
}

/** Strict-Mode-safe peek for a fresh handoff matching `mediaId`. */
export function peekTrailerHandoff(mediaId: string): TrailerHandoff | null {
  if (!pending) return null;
  const age = Date.now() - pending.capturedAt;
  if (age > HANDOFF_TTL_MS || pending.mediaId !== mediaId) {
    if (age > HANDOFF_TTL_MS) pending = null;
    return null;
  }
  return {
    mediaId: pending.mediaId,
    videoId: pending.videoId,
    currentTime: pending.currentTime,
    muted: pending.muted,
  };
}

/** Clears the handoff once `/media/[id]` has mounted and consumed it. */
export function clearTrailerHandoff(mediaId: string): void {
  if (pending?.mediaId === mediaId) {
    pending = null;
  }
}
