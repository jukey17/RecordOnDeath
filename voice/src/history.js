import { FRAME, RATE, dbfs, rms } from './audio.js';

/** What the bot knew when it heard a frame. */
export const State = { EMPTY: 0, ABSENT: 1, SILENT: 2, VOICE: 3 };
const VOICE = dbfs(-60);

/** Keeps the last seconds of the mix, in memory only. */
export class History {
  /** The position after the last sample. */
  end = 0;
  #pcm;
  #states;

  constructor(seconds) {
    this.#pcm = new Int16Array(seconds * RATE);
    this.#states = new Uint8Array(this.#pcm.length / FRAME);
  }

  get length() {
    return this.#pcm.length;
  }

  /**
   * Appends a frame. The state is EMPTY when there is nobody to record and ABSENT when the bot cannot hear them.
   * The mix is late, so a voice from just before a disconnect comes with the state after it, and still counts.
   */
  write(pcm, state) {
    this.#pcm.set(pcm, this.end % this.length);
    this.#states[(this.end / FRAME) % this.#states.length] =
      rms(pcm) > VOICE ? State.VOICE : state;
    this.end += FRAME;
  }

  /**
   * Copies the samples between two positions, with silence for what is not there.
   * Returns null if everything asked for is older than what is kept.
   */
  slice(from, to) {
    const first = Math.max(0, this.end - this.length);
    if (to <= first) return null;
    const pcm = new Int16Array(to - from);
    const states = new Set();
    const start = Math.max(from, first);
    const stop = Math.min(to, this.end);
    for (let at = start; at < stop;) {
      const next = Math.min(stop, at - (at % FRAME) + FRAME);
      states.add(this.#states[Math.floor(at / FRAME) % this.#states.length]);
      const index = at % this.length;
      pcm.set(this.#pcm.subarray(index, index + next - at), at - from);
      at = next;
    }
    return { pcm, voice: states.has(State.VOICE), absent: states.size === 1 && states.has(State.ABSENT) };
  }
}
