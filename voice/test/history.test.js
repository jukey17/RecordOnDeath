import assert from 'node:assert/strict';
import { test } from 'node:test';
import { FRAME, RATE } from '../src/audio.js';
import { History, State } from '../src/history.js';

/** Every frame has its number as its samples. */
function fill(history, frames, state) {
  for (let n = 0; n < frames; n++) history.write(new Int16Array(FRAME).fill(history.end / FRAME), state);
}

test('cuts at the sample, also where the memory wraps around', () => {
  const history = new History(1);
  fill(history, 120, State.SILENT);
  const { pcm } = history.slice(95 * FRAME + 10, 105 * FRAME + 10);
  assert.equal(pcm.length, 10 * FRAME);
  assert.deepEqual([pcm[0], pcm[FRAME - 11], pcm[FRAME - 10], pcm.at(-1)], [95, 95, 96, 105]);
});

test('is silent before the start of what is kept', () => {
  const history = new History(1);
  fill(history, 120, State.SILENT);
  const { pcm } = history.slice(69 * FRAME, 71 * FRAME);
  assert.deepEqual([pcm[0], pcm[FRAME - 1], pcm[FRAME]], [0, 0, 70]);
  assert.equal(history.slice(60 * FRAME, 70 * FRAME), null);
});

test('is silent before the start of the bot', () => {
  const history = new History(1);
  fill(history, 10, State.SILENT);
  assert.equal(history.slice(-RATE, 10 * FRAME).pcm.length, RATE + 10 * FRAME);
  assert.equal(history.slice(-RATE, 0), null);
});

test('knows whether there was a voice and whether the bot was there', () => {
  const history = new History(2);
  fill(history, 10, State.EMPTY);
  fill(history, 10, State.ABSENT);
  fill(history, 10, State.SILENT);
  history.write(new Int16Array(FRAME).fill(1000), State.SILENT);
  const ask = (from, to) => {
    const { voice, absent } = history.slice(from * FRAME, to * FRAME);
    return [voice, absent];
  };
  assert.deepEqual(ask(0, 10), [false, false]);
  assert.deepEqual(ask(10, 20), [false, true]);
  assert.deepEqual(ask(10, 21), [false, false]);
  assert.deepEqual(ask(20, 30), [false, false]);
  assert.deepEqual(ask(0, 31), [true, false]);
  history.write(new Int16Array(FRAME).fill(1000), State.ABSENT); // said just before a disconnect
  assert.deepEqual(ask(31, 32), [true, false]);
});
