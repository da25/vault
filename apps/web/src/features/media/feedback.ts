let audio: AudioContext | undefined;

export function feedback(enabled: boolean, kind: "open" | "play") {
  if (!enabled || typeof AudioContext === "undefined") return;
  try {
    audio ??= new AudioContext();
    const context = audio;
    void context.resume().then(() => {
      const tone = context.createOscillator();
      const gain = context.createGain();
      const time = context.currentTime;
      tone.frequency.setValueAtTime(kind === "open" ? 420 : 580, time);
      tone.frequency.exponentialRampToValueAtTime(kind === "open" ? 600 : 790, time + 0.065);
      gain.gain.setValueAtTime(0.0001, time);
      gain.gain.exponentialRampToValueAtTime(0.045, time + 0.018);
      gain.gain.exponentialRampToValueAtTime(0.0001, time + 0.12);
      tone.connect(gain).connect(context.destination);
      tone.start(time);
      tone.stop(time + 0.13);
      tone.onended = () => { tone.disconnect(); gain.disconnect(); };
    }).catch(() => {});
  } catch {
    // Feedback is optional on devices without working audio.
  }
}
