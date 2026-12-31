import { joinVoiceChannel, VoiceConnectionStatus as Status } from '@discordjs/voice';
import { State } from './history.js';

const REJOIN = 5_000;
const STUCK = 15_000;

/** Keeps the bot in the voice channel while someone to record is there and someone plays. */
export class Call {
  #channel;
  #players;
  #exclude;
  #mixer;
  #failures;
  #now;
  #log;
  #join;
  #connection = null;
  #since = 0;

  /**
   * @param players how many are on the Minecraft server
   * @param now the current position
   */
  constructor({ channel, players, exclude, mixer, failures, now, log, join = joinVoiceChannel }) {
    this.#channel = channel;
    this.#players = players;
    this.#exclude = exclude;
    this.#mixer = mixer;
    this.#failures = failures;
    this.#now = now;
    this.#log = log;
    this.#join = join;
  }

  /** Whether someone to record is in the channel. */
  get #people() {
    const { guild, id } = this.#channel;
    return guild.voiceStates.cache.some((state) => state.channelId === id
      && state.id !== guild.client.user.id && !state.member?.user.bot && !this.#exclude.has(state.id));
  }

  get #wanted() {
    return this.#players.online > 0 && this.#people;
  }

  /**
   * Whether the bot hears the channel. Someone may have moved it to another one, which must not be recorded.
   * Only Discord knows where it is: the connection names the wanted channel as soon as it asks to go back.
   */
  get recording() {
    const { guild, id } = this.#channel;
    return this.#connection?.state.status === Status.Ready
      && guild.voiceStates.cache.get(guild.client.user.id)?.channelId === id;
  }

  get state() {
    if (this.recording) return State.SILENT;
    return this.#wanted ? State.ABSENT : State.EMPTY;
  }

  /** Joins, leaves or joins again as needed. To be called regularly. */
  update() {
    if (!this.#wanted) {
      this.leave();
      return;
    }
    if (!this.#connection) {
      this.#open();
      return;
    }
    if (this.recording) {
      this.#moved = false;
      return;
    }
    const { status } = this.#connection.state;
    const moved = status === Status.Ready;
    const limit = moved || status === Status.Disconnected ? REJOIN : STUCK;
    if (moved && !this.#moved) this.#since = performance.now();
    this.#moved = moved;
    if (performance.now() - this.#since < limit) return;
    if (limit === STUCK) this.#log('cannot join the call: does the bot have the permission Connect?');
    this.#since = performance.now();
    this.#connection.rejoin(this.#target);
  }
  #moved = false;

  leave() {
    this.#connection?.destroy();
  }

  get #target() {
    return { channelId: this.#channel.id, selfDeaf: false, selfMute: true };
  }

  #open() {
    const { guild } = this.#channel;
    const connection = this.#join({ ...this.#target, guildId: guild.id, adapterCreator: guild.voiceAdapterCreator });
    this.#connection = connection;
    this.#since = performance.now();
    this.#failures.watch(connection.receiver, (user) => this.#mixer.voice(user));
    connection.receiver.speaking.on('start', (user) => this.#listen(connection, user));
    connection.on('error', (error) => this.#log(`voice connection: ${error.message}`));
    connection.on('stateChange', (before, after) => {
      if (before.status === after.status) return;
      this.#since = performance.now();
      if (after.status === Status.Ready) {
        this.#mixer.reset();
        this.#log('joined the call');
      } else if (after.status === Status.Destroyed) {
        if (this.#connection === connection) this.#connection = null;
        this.#log(['left the call', ...this.#mixer.report()].join('\n  '));
        this.#mixer.clear();
      } else if (before.status === Status.Ready) {
        this.#log('disconnected from the call');
      }
    });
  }

  #listen(connection, user) {
    if (connection !== this.#connection || this.#exclude.has(user) || connection.receiver.subscriptions.has(user)) return;
    const stream = connection.receiver.subscribe(user);
    stream.on('data', (packet) => {
      if (this.recording) this.#mixer.push(user, packet, this.#now());
    });
    stream.on('error', (error) => this.#log(`receiving: ${error.message}`));
    // The library ends the stream after an error, and reports no new start while the user keeps talking.
    stream.on('close', () => setImmediate(() => this.#listen(connection, user)));
  }
}
