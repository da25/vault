import { decodeAudioData, playSound } from "@/lib/sounds/sound-engine";
import { clickSoftSound } from "@/lib/sounds/click-soft";
import { close001Sound } from "@/lib/sounds/close-001";
import { select001Sound } from "@/lib/sounds/select-001";

export type FeedbackKind = "open" | "close" | "play";

const SOUNDS: Record<FeedbackKind, { dataUri: string; volume: number }> = {
  open: { dataUri: clickSoftSound.dataUri, volume: 0.24 },
  close: { dataUri: close001Sound.dataUri, volume: 0.16 },
  play: { dataUri: select001Sound.dataUri, volume: 0.26 },
};

export function warmFeedback() {
  if (typeof AudioContext === "undefined") return;
  for (const asset of Object.values(SOUNDS)) {
    void decodeAudioData(asset.dataUri).catch(() => {});
  }
}

export function feedback(enabled: boolean, kind: FeedbackKind) {
  if (!enabled || typeof AudioContext === "undefined") return;
  const asset = SOUNDS[kind];
  void playSound(asset.dataUri, { volume: asset.volume }).catch(() => {
    // Feedback is optional on devices without working audio.
  });
}
