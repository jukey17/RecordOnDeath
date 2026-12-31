import assert from 'node:assert/strict';
import { once } from 'node:events';
import { request } from 'node:http';
import { after, before, test } from 'node:test';
import { FRAME, RATE } from '../src/audio.js';
import { History, State } from '../src/history.js';
import { Players } from '../src/players.js';
import { createVoiceServer } from '../src/server.js';

const DELAY = 100;
const history = new History(30);
const zero = Date.now() - 60_000; // the bot has been running for a minute
const position = (time) => ((time + DELAY - zero) * RATE) / 1000;
const players = new Players();
let saved = 0;
const server = createVoiceServer({ history, position, players, saving: () => saved++, log: assert.fail });
let url;

const write = (frames, state, sample = 0) => {
  for (let n = 0; n < frames; n++) history.write(new Int16Array(FRAME).fill(sample), state);
};
const get = (from, to, init) => fetch(`${url}/voice?from=${from}&to=${to}`, init);

before(async () => {
  // Seconds 0-40: nobody. 40-45: somebody, but no bot. 45-50: silence. 50-55: a voice.
  write(2000, State.EMPTY);
  write(250, State.ABSENT);
  write(250, State.SILENT);
  write(250, State.SILENT, 1000);
  await once(server.listen(0, '127.0.0.1'), 'listening');
  url = `http://127.0.0.1:${server.address().port}`;
});
after(() => server.close());

test('a voice is Ogg', async () => {
  const response = await get(zero + 46_000, zero + 52_000);
  assert.equal(response.status, 200);
  assert.equal(response.headers.get('content-type'), 'audio/ogg');
  const bytes = Buffer.from(await response.arrayBuffer());
  assert.equal(bytes.toString('latin1', 0, 4), 'OggS');
  assert.equal(Number(bytes.readBigUInt64LE(bytes.lastIndexOf('OggS') + 6)), 6 * RATE + 312);
});

test('nobody spoke or nobody was there', async () => {
  assert.equal((await get(zero + 46_000, zero + 49_000)).status, 204);
  assert.equal((await get(zero + 30_000, zero + 39_000)).status, 204);
});

test('takes the delay of the voices into account', async () => {
  assert.equal((await get(zero + 49_000, zero + 49_900)).status, 204);
  assert.equal((await get(zero + 49_000, zero + 49_950)).status, 200);
});

test('the bot was not in the call', async () => {
  assert.equal((await get(zero + 41_000, zero + 44_000)).status, 503);
});

test('older than what is kept', async () => {
  assert.equal((await get(zero, zero + 10_000)).status, 410);
});

test('waits for what is not there yet', async () => {
  const response = get(zero + 54_000, zero + 56_000);
  assert.equal(await Promise.race([response, new Promise((resolve) => setTimeout(resolve, 200, 'waiting'))]), 'waiting');
  write(100, State.SILENT);
  assert.equal((await response).status, 200);
});

test('tells when a voice is handed out, but not when there is none', async () => {
  saved = 0;
  assert.equal((await get(zero + 46_000, zero + 49_000)).status, 204);
  assert.equal((await get(zero + 41_000, zero + 44_000)).status, 503);
  assert.equal((await get(zero, zero + 10_000)).status, 410);
  assert.equal((await get(5, 5)).status, 400);
  assert.equal(saved, 0);
  assert.equal((await get(zero + 46_000, zero + 52_000)).status, 200);
  assert.equal(saved, 1);
});

test('takes the number of players', async () => {
  const put = (query, method = 'PUT') => fetch(`${url}/players${query}`, { method });
  assert.equal((await put('?online=3')).status, 204);
  assert.equal(players.online, 3);
  for (const query of ['', '?online=', '?online=-1', '?online=x', '?online=1e2']) {
    assert.equal((await put(query)).status, 400, query);
  }
  const refused = await put('?online=5', 'POST');
  assert.equal(refused.status, 405);
  assert.equal(refused.headers.get('allow'), 'PUT');
  assert.equal(players.online, 3);
  assert.equal((await put('?online=0')).status, 204);
  assert.equal(players.online, 0);
});

test('refuses nonsense', async () => {
  const now = Date.now();
  for (const [from, to] of [['', ''], ['x', now], [now, now], [now, now - 1], [now - 31_000, now], [now, now + 60_000], [-5, 5]]) {
    assert.equal((await get(from, to)).status, 400, `${from} ${to}`);
  }
  assert.equal((await fetch(`${url}/`)).status, 404);
  assert.equal((await fetch(`${url}/constructor`)).status, 404);
  assert.equal((await get(1, 2, { method: 'POST' })).status, 405);
});

test('refuses a web page that points its own name at this machine', async () => {
  const status = async (host) => {
    const [response] = await once(request(`${url}/voice?from=${zero + 46_000}&to=${zero + 49_000}`, { headers: { host } }).end(), 'response');
    response.resume();
    return response.statusCode;
  };
  for (const host of ['127.0.0.1:8765', '[::1]:8765', 'localhost:8765', 'voice-bot', 'host.docker.internal:8765']) {
    assert.equal(await status(host), 204, host);
  }
  for (const host of ['evil.example', 'evil.example:8765', '127.0.0.1.evil.example', 'internal.evil.example', 'evil.example.']) {
    assert.equal(await status(host), 403, host);
  }
});
