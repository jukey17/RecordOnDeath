import { dbfs, rms } from './audio.js';

/** About what voices in Discord have on average, so that most of them change little. */
const TARGET = dbfs(-26);
/** Anything quieter is no speech and does not change the gain. */
const SPEECH = dbfs(-50);
const MAX_GAIN = 10 ** (12 / 20);
/** Share of a frame of 20 ms in the average: it follows within about 3 seconds of speech. */
const WEIGHT = 1 / 150;

/** Brings the voice of one person slowly to the same loudness as the others. */
export class Level {
  gain = 1;
  #power = TARGET ** 2;

  /** The average of the speech so far, before the gain, in dBFS. */
  get loudness() {
    return 10 * Math.log10(this.#power / 32768 ** 2);
  }

  /** Changes the samples in place. */
  apply(pcm) {
    const before = this.gain;
    const loudness = rms(pcm);
    if (loudness > SPEECH) {
      this.#power += (loudness ** 2 - this.#power) * WEIGHT;
      this.gain = Math.min(MAX_GAIN, Math.max(1 / MAX_GAIN, TARGET / Math.sqrt(this.#power)));
    }
    for (let i = 0; i < pcm.length; i++) {
      const gain = before + ((this.gain - before) * i) / pcm.length; // no step between frames
      pcm[i] = Math.max(-32768, Math.min(32767, pcm[i] * gain));
    }
  }
}
