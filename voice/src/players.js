/** The plugin repeats itself every 10 seconds. Without that, the Minecraft server is gone. */
const STALE = 30_000;

/** What the plugin said last about how many players are on the Minecraft server. */
export class Players {
  #online = 0;
  #since = 0;

  set(online) {
    this.#online = online;
    this.#since = performance.now();
  }

  get online() {
    return performance.now() - this.#since < STALE ? this.#online : 0;
  }
}
