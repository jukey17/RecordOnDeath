/** Everything here is 48 kHz, 16 bit and mono. A position is a number of samples since the start. */
export const RATE = 48_000;
/** 20 ms, the length of a packet of Discord. */
export const FRAME = 960;

export function rms(pcm) {
  let sum = 0;
  for (const sample of pcm) sum += sample * sample;
  return Math.sqrt(sum / pcm.length);
}

/** The RMS value of a level relative to full scale. */
export const dbfs = (db) => 32768 * 10 ** (db / 20);
