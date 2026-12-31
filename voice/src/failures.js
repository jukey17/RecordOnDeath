const DETAILS = 6;

/** Notes the packets that cannot be decrypted, but never what is in them. */
export class Failures {
  #count = 0;
  #details = [];

  /**
   * Watches a receiver of @discordjs/voice. It drops such packets without a word, so this wraps two internal
   * methods of the pinned version.
   *
   * @param voiceOf returns the voice of the mixer for a user
   */
  watch(receiver, voiceOf) {
    const { decrypt, parsePacket } = receiver;
    let payload = null;
    receiver.decrypt = (...args) => (payload = decrypt.apply(receiver, args));
    receiver.parsePacket = (rtp, ...args) => {
      payload = null;
      const packet = parsePacket.call(receiver, rtp, ...args);
      if (!packet && payload) this.#dropped(voiceOf(args[3]), rtp, payload);
      return packet;
    };
  }

  #dropped(voice, rtp, payload) {
    const extension = rtp[0] & 0x10 ? rtp.readUInt16BE(12 + 4 * (rtp[0] & 0x0f) + 2) * 4 : 0;
    const padding = rtp[0] & 0x20 ? payload.at(-1) ?? 0 : 0;
    const audio = payload.subarray(extension, Math.max(extension, payload.length - padding));
    if (!audio.length) {
      voice.empty++; // only padding, which clients send every few seconds; no voice is lost
      return;
    }
    this.#count++;
    if (this.#details.length === DETAILS) return;
    this.#details.push(`participant ${voice.number}: ${audio.length} bytes, ${padding} of padding, `
      + `sequence ${rtp.readUInt16BE(2)}, timestamp ${rtp.readUInt32BE(4)}, `
      + `${audio.subarray(-2).toString('hex') === 'fafa' ? 'encrypted' : 'not marked as encrypted'}`);
  }

  /** The text for the log about what happened since the last call, or null. */
  take() {
    if (!this.#count) return null;
    const text = [`${this.#count} packets could not be decrypted, the first ones:`, ...this.#details].join('\n  ');
    this.#count = 0;
    this.#details = [];
    return text;
  }
}
