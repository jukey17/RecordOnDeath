import assert from 'node:assert/strict';
import { test } from 'node:test';
import { Status } from '../src/status.js';

function setup(t) {
  let time = 0;
  t.mock.method(performance, 'now', () => time);
  const shown = [];
  const status = new Status(({ status: name, activities }) => shown.push([name, activities[0]?.state].join(' ').trim()));
  const after = (ms, recording) => {
    time += ms;
    status.update(recording);
    return shown.splice(0);
  };
  return { status, after };
}

test('is offline outside the call and online in it', (t) => {
  const { after } = setup(t);
  assert.deepEqual(after(0, false), []); // it starts like that
  assert.deepEqual(after(500, true), ['online Recording this call']);
  assert.deepEqual(after(60_000, true), []);
  assert.deepEqual(after(500, false), ['invisible']);
});

test('shows for a while that a replay is saved', (t) => {
  const { status, after } = setup(t);
  after(0, true);
  after(60_000, true);
  status.saving();
  assert.deepEqual(after(500, true), ['dnd Saving the replay of a death']);
  assert.deepEqual(after(9_000, true), []);
  assert.deepEqual(after(1_000, true), ['online Recording this call']);
  status.saving();
  assert.deepEqual(after(6_000, false), ['invisible']); // not in the call any more
});

test('does not change more often than Discord allows', (t) => {
  const { after } = setup(t);
  assert.equal(after(0, true).length, 1);
  assert.deepEqual(after(1_000, false), []);
  assert.deepEqual(after(1_000, true), []);
  assert.deepEqual(after(1_000, false), []);
  assert.deepEqual(after(2_000, false), ['invisible']);
});

test('shows the status again in a new session', (t) => {
  const { status, after } = setup(t);
  after(0, true);
  status.reset();
  assert.deepEqual(after(6_000, true), ['online Recording this call']);
});
