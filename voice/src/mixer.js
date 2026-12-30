import opus from '@discordjs/opus';
import { FRAME, RATE } from './audio.js';
import { Level } from './level.js';

/** The mix is made this much later than the wall clock, so late packets still find their place. */
export const LAG = RATE * 0.4;
/** Within speech, a packet is placed by its RTP timestamp unless that is this far from its arrival. */
const RESYNC = RATE * 0.2;
const RING = RATE * 4;

class Voice {
  packets = 0;
  /** Gaps in the sequence numbers, including the empty packets. */
  missing = 0;
  empty = 0;
  late = 0;
  broken = 0;
  ssrc = null;
  level = new Level();

  constructor(number) {
    this.number = number;
  }
}

/** Mixes the voices of all participants on one timeline. */
export class Mixer {
  /** Everything before this position has been handed to the sink. */
  written = 0;
  #voices = new Map();
  #ring = new Int32Array(RING);
  #sink;

  constructor(/** @type {(pcm: Int16Array) => void} */ sink) {
    this.#sink = sink;
  }

  /** The logs name people by a number only. */
  voice(user) {
    let voice = this.#voices.get(user);
    if (!voice) this.#voices.set(user, (voice = new Voice(this.#voices.size + 1)));
    return voice;
  }

  /** After a reconnect of the bot, the packets sent meanwhile are not lost packets. */
  reset() {
    for (const voice of this.#voices.values()) voice.ssrc = null;
  }

  /** Forgets the participants after a call. */
  clear() {
    this.#voices.clear();
  }

  /** Adds an Opus packet that arrived at the given position. */
  push(user, packet, arrival) {
    this.render(arrival - LAG);
    const v = this.voice(user);
    const natural = Math.round(arrival) - FRAME;
    if (v.ssrc !== packet.ssrc) {
      v.ssrc = packet.ssrc;
      v.decoder = new opus.OpusEncoder(RATE, 2);
      v.position = natural;
    } else {
      const step = ((packet.sequence - v.sequence + 0x18000) & 0xffff) - 0x8000;
      if (step <= 0) { // the decoder is already past it
        v.late++;
        v.missing = Math.max(0, v.missing - 1);
        return;
      }
      v.missing += step - 1;
      const predicted = v.position + ((packet.timestamp - v.timestamp) >>> 0);
      // They differ at the start of a sentence, if the sender does not count the pause.
      v.position = Math.abs(natural - predicted) > RESYNC ? natural : predicted;
    }
    v.packets++;
    v.sequence = packet.sequence;
    v.timestamp = packet.timestamp;

    let pcm;
    try {
      const stereo = v.decoder.decode(packet.payload);
      pcm = new Int16Array(stereo.length / 4);
      for (let i = 0; i < pcm.length; i++) pcm[i] = (stereo.readInt16LE(i * 4) + stereo.readInt16LE(i * 4 + 2)) >> 1;
    } catch {
      v.broken++;
      return;
    }
    if (v.position < this.written) {
      v.late++;
      return;
    }
    v.level.apply(pcm);
    for (let i = 0; i < pcm.length; i++) this.#ring[(v.position + i) % RING] += pcm[i];
  }

  /** Hands everything up to the given position to the sink, in frames. */
  render(until) {
    while (this.written + FRAME <= until) {
      const out = new Int16Array(FRAME);
      for (let i = 0; i < FRAME; i++) {
        const at = (this.written + i) % RING;
        out[i] = Math.max(-32768, Math.min(32767, this.#ring[at]));
        this.#ring[at] = 0;
      }
      this.written += FRAME;
      this.#sink(out);
    }
  }

  report() {
    return [...this.#voices.values()].map((v) => `participant ${v.number}: ${v.packets} packets, `
      + `${v.missing} missing (${v.empty} were empty), ${v.late} late, ${v.broken} broken, `
      + `loudness ${v.level.loudness.toFixed(0)} dBFS, gain ${(20 * Math.log10(v.level.gain)).toFixed(0)} dB`);
  }
}
