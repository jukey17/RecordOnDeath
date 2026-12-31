import { ActivityType } from 'discord.js';

/** Handing out a voice takes about a second, which nobody would notice. */
const SAVING = 10_000;
/** Discord ignores more than 5 changes within 20 seconds, and would keep showing the wrong one. */
const PAUSE = 5_000;

/** Offline outside the call. */
export const OFFLINE = { status: 'invisible', activities: [] };
const RECORDING = { status: 'online', activities: [{ type: ActivityType.Custom, name: 'recording', state: 'Recording this call' }] };
const SAVED = { status: 'dnd', activities: [{ type: ActivityType.Custom, name: 'saving', state: 'Saving the replay of a death' }] };

/** Shows in Discord what the bot is doing. */
export class Status {
  #show;
  #shown = OFFLINE;
  #changed = -Infinity;
  #saved = -Infinity;

  /** @param show sets the presence of the bot, which starts as OFFLINE */
  constructor(show) {
    this.#show = show;
  }

  /** After a reconnect, Discord may not have the last status. */
  reset() {
    this.#shown = null;
  }

  /** The plugin gets the voices for a replay. */
  saving() {
    this.#saved = performance.now();
  }

  /** To be called regularly. */
  update(recording) {
    const now = performance.now();
    let wanted = OFFLINE;
    if (recording) wanted = now - this.#saved < SAVING ? SAVED : RECORDING;
    if (wanted === this.#shown || now - this.#changed < PAUSE) return;
    this.#shown = wanted;
    this.#changed = now;
    this.#show(wanted);
  }
}
