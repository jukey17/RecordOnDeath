import opus from '@discordjs/opus';
import { FRAME, RATE } from '../src/audio.js';

export function tone(hz, length, amplitude = 8000) {
  return Int16Array.from({ length }, (_, i) => amplitude * Math.sin((2 * Math.PI * hz * i) / RATE));
}

/** Share of the energy of 5 ms at the given frequency: 1 for a pure tone, 0 for silence. */
export function share(pcm, at, hz) {
  at = Math.round(at);
  let re = 0, im = 0, energy = 0;
  for (let i = 0; i < 240; i++) {
    const sample = pcm[at + i];
    re += sample * Math.cos((2 * Math.PI * hz * i) / RATE);
    im += sample * Math.sin((2 * Math.PI * hz * i) / RATE);
    energy += sample ** 2;
  }
  return Math.sqrt(energy / 240) > 150 ? (2 * (re * re + im * im)) / (240 * energy) : 0;
}

/** Packets of a continuous tone, as Discord delivers them. */
export function speech({ hz, ssrc = 1, frames, sequence = 0, timestamp = 0, amplitude }) {
  const encoder = new opus.OpusEncoder(RATE, 2);
  const mono = tone(hz, frames * FRAME, amplitude);
  return Array.from({ length: frames }, (_, n) => {
    const stereo = new Int16Array(FRAME * 2).map((_, i) => mono[n * FRAME + (i >> 1)]);
    return {
      payload: encoder.encode(Buffer.from(stereo.buffer)),
      sequence: (sequence + n) & 0xffff,
      timestamp: (timestamp + n * FRAME) >>> 0,
      ssrc,
    };
  });
}
