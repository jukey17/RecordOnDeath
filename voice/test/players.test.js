import assert from 'node:assert/strict';
import { test } from 'node:test';
import { Players } from '../src/players.js';

test('nobody plays until the plugin says so, nor when it falls silent', (t) => {
  let time = 0;
  t.mock.method(performance, 'now', () => time);
  const players = new Players();
  assert.equal(players.online, 0);
  players.set(2);
  time += 29_000;
  assert.equal(players.online, 2);
  players.set(2);
  time += 29_000;
  assert.equal(players.online, 2);
  time += 2_000;
  assert.equal(players.online, 0);
});
