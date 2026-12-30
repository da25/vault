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

/** Warm cinema sub-bass bloom + subtle fifth shimmer for Zoom-Through entry. */
export function playZoomEntrySound(enabled: boolean): void {
  if (!enabled || typeof AudioContext === "undefined" || isReducedMotion()) return;
  try {
    const ctx = new AudioContext();
    if (ctx.state === "suspended") {
      void ctx.close();
      return;
    }
    const now = ctx.currentTime;
    const osc1 = ctx.createOscillator();
    const osc2 = ctx.createOscillator();
    const filter = ctx.createBiquadFilter();
    const gain = ctx.createGain();

    osc1.type = "sine";
    osc2.type = "triangle";
    osc1.frequency.setValueAtTime(55, now);
    osc1.frequency.exponentialRampToValueAtTime(82.4, now + 0.55);
    osc2.frequency.setValueAtTime(164.8, now);
    osc2.frequency.exponentialRampToValueAtTime(220, now + 0.55);

    filter.type = "lowpass";
    filter.frequency.setValueAtTime(260, now);
    filter.frequency.exponentialRampToValueAtTime(900, now + 0.45);

    gain.gain.setValueAtTime(0.0001, now);
    gain.gain.exponentialRampToValueAtTime(0.14, now + 0.16);
    gain.gain.exponentialRampToValueAtTime(0.0001, now + 0.85);

    osc1.connect(filter);
    osc2.connect(filter);
    filter.connect(gain);
    gain.connect(ctx.destination);

    osc1.start(now);
    osc2.start(now);
    osc1.stop(now + 0.9);
    osc2.stop(now + 0.9);
    window.setTimeout(() => void ctx.close(), 1200);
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
