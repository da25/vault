/**
 * Synthesized Web Audio cinema ceremony cues (Zoom-Through entry + CRT power-off).
 * Respects Vault's `sound` preference and `prefers-reduced-motion: reduce`,
 * and fails silently if the browser blocks AudioContext before a user gesture.
 */

function isReducedMotion(): boolean {
  return (
    typeof window !== "undefined" && window.matchMedia("(prefers-reduced-motion: reduce)").matches
  );
}

/** Golden Hour cinema room swell: C2->F2 warm sine lift into an airy Fmaj9 bloom. */
export function playZoomEntrySound(enabled: boolean): void {
  if (!enabled || typeof AudioContext === "undefined" || isReducedMotion()) return;
  try {
    const ctx = new AudioContext();
    if (ctx.state === "suspended") {
      void ctx.close();
      return;
    }
    const now = ctx.currentTime;
    const master = ctx.createGain();
    master.gain.value = 0.85;
    master.connect(ctx.destination);

    // Warm rising room cushion (C2 -> F2)
    const sub = ctx.createOscillator();
    const subGain = ctx.createGain();
    sub.type = "sine";
    sub.frequency.setValueAtTime(65.41, now);
    sub.frequency.exponentialRampToValueAtTime(87.31, now + 0.48);
    subGain.gain.setValueAtTime(0.0001, now);
    subGain.gain.exponentialRampToValueAtTime(0.22, now + 0.32);
    subGain.gain.exponentialRampToValueAtTime(0.0001, now + 1.7);
    sub.connect(subGain);
    subGain.connect(master);
    sub.start(now);
    sub.stop(now + 1.75);

    // Airy Fmaj9 cinema bloom (F4, A4, C5, E5, G5)
    const filter = ctx.createBiquadFilter();
    filter.type = "lowpass";
    filter.frequency.setValueAtTime(1600, now + 0.08);
    filter.connect(master);

    const chordVoices = [349.23, 440.0, 523.25, 659.25, 783.99] as const;
    for (const [idx, freq] of chordVoices.entries()) {
      const osc = ctx.createOscillator();
      const voiceGain = ctx.createGain();
      osc.type = idx < 2 ? "triangle" : "sine";
      osc.frequency.setValueAtTime(freq, now + 0.08);
      osc.detune.setValueAtTime((idx - 2) * 4, now + 0.08);
      voiceGain.gain.setValueAtTime(0.0001, now + 0.08);
      voiceGain.gain.exponentialRampToValueAtTime(idx < 2 ? 0.032 : 0.044, now + 0.52);
      voiceGain.gain.exponentialRampToValueAtTime(0.0001, now + 1.8);
      osc.connect(voiceGain);
      voiceGain.connect(filter);
      osc.start(now + 0.08);
      osc.stop(now + 1.85);
    }

    window.setTimeout(() => void ctx.close(), 2200);
  } catch {
    // Optional audio cue; ignore restricted contexts.
  }
}

/** Classic CRT TV switch-off sound: short static hiss + flyback pitch drop + relay thump. */
export function playCrtShutdownSound(enabled: boolean): void {
  if (!enabled || typeof AudioContext === "undefined" || isReducedMotion()) return;
  try {
    const ctx = new AudioContext();
    const now = ctx.currentTime;

    const bufferSize = Math.floor(ctx.sampleRate * 0.11);
    const noiseBuffer = ctx.createBuffer(1, bufferSize, ctx.sampleRate);
    const channel = noiseBuffer.getChannelData(0);
    for (let i = 0; i < bufferSize; i++) {
      channel[i] = Math.random() * 2 - 1;
    }

    const whiteNoise = ctx.createBufferSource();
    whiteNoise.buffer = noiseBuffer;

    const bandpass = ctx.createBiquadFilter();
    bandpass.type = "bandpass";
    bandpass.frequency.setValueAtTime(3200, now);
    bandpass.Q.value = 0.8;

    const noiseGain = ctx.createGain();
    noiseGain.gain.setValueAtTime(0.001, now);
    noiseGain.gain.linearRampToValueAtTime(0.09, now + 0.015);
    noiseGain.gain.exponentialRampToValueAtTime(0.0001, now + 0.105);

    whiteNoise.connect(bandpass);
    bandpass.connect(noiseGain);
    noiseGain.connect(ctx.destination);
    whiteNoise.start(now);
    whiteNoise.stop(now + 0.11);

    const chirp = ctx.createOscillator();
    const chirpGain = ctx.createGain();
    chirp.type = "sine";
    chirp.frequency.setValueAtTime(6800, now + 0.04);
    chirp.frequency.exponentialRampToValueAtTime(160, now + 0.24);
    chirpGain.gain.setValueAtTime(0.0001, now + 0.04);
    chirpGain.gain.linearRampToValueAtTime(0.065, now + 0.06);
    chirpGain.gain.exponentialRampToValueAtTime(0.0001, now + 0.26);
    chirp.connect(chirpGain);
    chirpGain.connect(ctx.destination);
    chirp.start(now + 0.04);
    chirp.stop(now + 0.28);

    const thump = ctx.createOscillator();
    const thumpGain = ctx.createGain();
    thump.type = "sine";
    thump.frequency.setValueAtTime(92, now + 0.03);
    thump.frequency.exponentialRampToValueAtTime(32, now + 0.19);
    thumpGain.gain.setValueAtTime(0.18, now + 0.03);
    thumpGain.gain.exponentialRampToValueAtTime(0.0001, now + 0.21);
    thump.connect(thumpGain);
    thumpGain.connect(ctx.destination);
    thump.start(now + 0.03);
    thump.stop(now + 0.23);

    window.setTimeout(() => void ctx.close(), 900);
  } catch {
    // Optional audio cue; ignore restricted contexts.
  }
}
