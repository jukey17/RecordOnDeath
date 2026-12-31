import { VoiceReceiver, VoiceConnectionStatus as Status } from '@discordjs/voice';
import assert from 'node:assert/strict';
import crypto from 'node:crypto';
import { EventEmitter } from 'node:events';
import { setTimeout as sleep } from 'node:timers/promises';
import { test } from 'node:test';
import { Call } from '../src/call.js';
import { Failures } from '../src/failures.js';
import { State } from '../src/history.js';

const KEY = crypto.randomBytes(32);

class Connection extends EventEmitter {
  rejoins = 0;
  state = { status: Status.Signalling };

  constructor(config) {
    super();
    this.joinConfig = config;
    this.receiver = new VoiceReceiver(this);
    this.receiver.connectionData = { encryptionMode: 'aead_aes256_gcm_rtpsize', nonceBuffer: Buffer.alloc(12), secretKey: KEY };
  }

  /** With an end-to-end decryption that fails for the text "bad" and for nothing. */
  become(status) {
    const before = this.state;
    const dave = { decrypt: (payload) => (payload.includes('bad') || !payload.length ? null : payload) };
    this.state = { status, networking: { state: { code: 4, dave } } };
    this.emit('stateChange', before, this.state);
  }

  /** Like the library, this names the wanted channel before the bot is there. */
  rejoin(config) {
    this.rejoins++;
    Object.assign(this.joinConfig, config);
  }
  destroy() { this.become(Status.Destroyed); }

  hear(ssrc, sequence, text, key = KEY, flags = 0x8078) {
    const extended = flags & 0x1000;
    const header = Buffer.alloc(extended ? 16 : 12);
    if (extended) header.writeUInt32BE(0xbede0001, 12); // the text starts with 4 bytes of extension
    header.writeUInt16BE(flags);
    header.writeUInt16BE(sequence, 2);
    header.writeUInt32BE(ssrc, 8);
    const nonce = Buffer.alloc(12);
    nonce.writeUInt32BE(sequence);
    const cipher = crypto.createCipheriv('aes-256-gcm', key, nonce).setAAD(header);
    this.receiver.onUdpMessage(Buffer.concat([header, cipher.update(text), cipher.final(), cipher.getAuthTag(), nonce.subarray(0, 4)]));
  }
}

function setup(exclude = []) {
  const people = new Map();
  const cache = { some: (test) => [...people.values()].some(test), get: (id) => people.get(id) };
  const guild = { id: 'guild', client: { user: { id: 'me' } }, voiceStates: { cache } };
  const enter = (id, { channelId = 'channel', bot = false } = {}) => people.set(id, { id, channelId, member: { user: { bot } } });
  const connections = [];
  const heard = [];
  const failures = new Failures();
  const voice = { number: 1, empty: 0 };
  const players = { online: 1 };
  const call = new Call({
    channel: { id: 'channel', guild }, players, exclude: new Set(exclude), failures, now: () => 0, log() {},
    mixer: { push: (user, packet) => heard.push(`${user}:${packet.payload}`), voice: () => voice, reset() {}, clear() {}, report: () => [] },
    join: (config) => connections[connections.push(new Connection(config)) - 1],
  });
  return { call, connections, enter, failures, heard, people, players, voice };
}

test('is in the call only while someone to record is there', () => {
  const { call, connections, enter, people } = setup(['excluded']);
  enter('me');
  enter('music', { bot: true });
  enter('excluded');
  enter('elsewhere', { channelId: 'other' });
  call.update();
  assert.equal(connections.length, 0);
  assert.equal(call.state, State.EMPTY);

  enter('steve');
  call.update();
  assert.equal(connections.length, 1);
  assert.equal(call.state, State.ABSENT);
  connections[0].become(Status.Ready);
  assert.equal(call.state, State.SILENT);

  people.delete('steve');
  call.update();
  assert.equal(connections[0].state.status, Status.Destroyed);
  assert.equal(call.state, State.EMPTY);
  enter('steve');
  call.update();
  assert.equal(connections.length, 2);
});

test('is in the call only while someone plays', () => {
  const { call, connections, enter, players } = setup();
  players.online = 0;
  enter('steve');
  enter('me');
  call.update();
  assert.equal(connections.length, 0);
  assert.equal(call.state, State.EMPTY);

  players.online = 1;
  assert.equal(call.state, State.ABSENT);
  call.update();
  connections[0].become(Status.Ready);
  assert.equal(call.state, State.SILENT);

  players.online = 0;
  call.update();
  assert.equal(connections[0].state.status, Status.Destroyed);
  assert.equal(call.state, State.EMPTY);
});

test('joins again after it was disconnected or moved', (t) => {
  let time = 0;
  t.mock.method(performance, 'now', () => time);
  const { call, connections, enter } = setup();
  enter('steve');
  enter('me');
  call.update();
  const [connection] = connections;
  const rejoinsAfter = (ms) => {
    time += ms;
    call.update();
    return connection.rejoins;
  };
  assert.equal(rejoinsAfter(14_000), 0);
  assert.equal(rejoinsAfter(2_000), 1); // stuck while joining
  connection.become(Status.Ready);
  assert.equal(rejoinsAfter(60_000), 1);
  connection.become(Status.Disconnected);
  assert.equal(call.state, State.ABSENT);
  assert.equal(rejoinsAfter(4_000), 1);
  assert.equal(rejoinsAfter(2_000), 2);
  connection.become(Status.Ready);
  enter('me', { channelId: 'other' });
  assert.equal(call.state, State.ABSENT);
  assert.equal(rejoinsAfter(0), 2);
  assert.equal(rejoinsAfter(6_000), 3);
  assert.equal(call.state, State.ABSENT); // it asked to go back, but is not there yet
  assert.equal(rejoinsAfter(6_000), 4);
  enter('me');
  assert.equal(call.state, State.SILENT);
  assert.equal(rejoinsAfter(60_000), 4);
  enter('me', { channelId: 'other' });
  assert.equal(rejoinsAfter(500), 4); // waits the second time, too
  assert.equal(rejoinsAfter(6_000), 5);
  assert.equal(connections.length, 1);
});

test('hears everyone but the excluded, also after an error', async () => {
  const { call, connections, enter, failures, heard, voice } = setup(['excluded']);
  enter('steve');
  enter('me');
  call.update();
  const [connection] = connections;
  connection.become(Status.Ready);
  connection.receiver.ssrcMap.update({ userId: 'steve', audioSSRC: 1 });
  connection.receiver.ssrcMap.update({ userId: 'excluded', audioSSRC: 2 });
  for (const [ssrc, sequence, text, key] of [
    [1, 1, 'one'], [2, 1, 'private'], [1, 2, 'x', crypto.randomBytes(32)], [1, 3, 'three'], [2, 2, 'private'], [1, 4, 'bad'], [1, 5, 'five'],
  ]) {
    connection.hear(ssrc, sequence, text, key);
    await sleep(10);
  }
  assert.deepEqual(heard, ['steve:one', 'steve:three', 'steve:five']);
  const text = failures.take();
  assert.match(text, /^1 packets .*\n  participant 1: 3 bytes, 0 of padding, sequence 4, .* not marked/);
  assert.doesNotMatch(text, /steve|bad/);
  assert.equal(failures.take(), null);

  connection.hear(1, 6, Buffer.alloc(54, 50), KEY, 0xb078); // only padding: nothing is lost
  assert.equal(voice.empty, 1);
  assert.equal(failures.take(), null);
  connection.hear(1, 7, Buffer.from('bad\x00\x02'), KEY, 0xa078);
  assert.match(failures.take(), /3 bytes, 2 of padding/);

  enter('me', { channelId: 'other' }); // a moderator moved the bot
  connection.hear(1, 8, 'elsewhere');
  await sleep(10);
  assert.equal(heard.length, 3);
  connection.destroy();
});
