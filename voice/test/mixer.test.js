import assert from 'node:assert/strict';
import { test } from 'node:test';
import { FRAME, RATE, rms } from '../src/audio.js';
import { Level } from '../src/level.js';
import { Mixer } from '../src/mixer.js';
import { share, speech, tone } from './sound.js';

function record(events, seconds) {
  const frames = [];
  const mixer = new Mixer((pcm) => frames.push(pcm));
  events.sort((a, b) => a[0] - b[0]);
  for (const [at, user, packet] of events) mixer.push(user, packet, at);
  mixer.render(seconds * RATE);
  const pcm = new Int16Array(frames.length * FRAME);
  frames.forEach((frame, n) => pcm.set(frame, n * FRAME));
  return { pcm, report: mixer.report() };
}

/** Packets that arrive in order from the given position on, each up to `jitter` ms late. */
function arrivals(user, packets, from, jitter = 0) {
  let seed = 1, last = 0;
  return packets.map((packet, n) => {
    seed = (seed * 16807) % 2147483647;
    last = Math.max(last, from + (n + 1) * FRAME + (seed / 2147483647) * jitter * 48);
    return [last, user, packet];
  });
}

test('jitter and overflowing counters leave no holes', () => {
  const packets = speech({ hz: 1000, frames: 100, sequence: 65_500, timestamp: 2 ** 32 - 20_000 });
  const { pcm, report } = record(arrivals('a', packets, RATE, 80), 4);
  for (let at = RATE + 9600; at < 3 * RATE - 4800; at += 240) assert(share(pcm, at, 1000) > 0.9, `hole at ${at}`);
  assert.equal(share(pcm, RATE / 2, 1000), 0);
  assert.match(report[0], /100 packets, 0 missing \(0 were empty\), 0 late, 0 broken/);
});

test('two people are both heard', () => {
  const { pcm } = record([
    ...arrivals('a', speech({ hz: 1000, ssrc: 1, frames: 50 }), RATE),
    ...arrivals('b', speech({ hz: 3000, ssrc: 2, frames: 50 }), RATE),
  ], 3);
  assert(share(pcm, 1.5 * RATE, 1000) > 0.3);
  assert(share(pcm, 1.5 * RATE, 3000) > 0.3);
});

test('speech after a pause is placed when it arrived, even if the sender did not count the pause', () => {
  const packets = speech({ hz: 1000, frames: 100 });
  const { pcm } = record([
    ...arrivals('a', packets.slice(0, 50), RATE), ...arrivals('a', packets.slice(50), 4 * RATE),
  ], 6);
  assert.equal(share(pcm, 3.9 * RATE, 1000), 0);
  assert(share(pcm, 4.1 * RATE, 1000) > 0.9);
  assert(share(pcm, 4.9 * RATE, 1000) > 0.9);
});

test('counts lost, late and broken packets', () => {
  const packets = speech({ hz: 1000, frames: 50 });
  packets[10].payload = Buffer.of(0xff);
  const events = arrivals('a', packets, RATE);
  events.splice(20, 1);
  events[30][0] = events[31][0] + 1;
  assert.match(record(events, 3).report[0], /48 packets, 1 missing \(0 were empty\), 1 late, 1 broken/);
});

test('brings quiet and loud voices to a similar level, and noise not', () => {
  const after = (amplitude) => {
    const level = new Level();
    let pcm;
    for (let n = 0; n < 750; n++) level.apply(pcm = tone(1000, FRAME, amplitude));
    return rms(pcm);
  };
  const [quiet, loud] = [after(700), after(8000)];
  assert(loud / quiet > 0.8 && loud / quiet < 1.25, `${quiet} ${loud}`);
  assert(Math.abs(after(60) - 60 / Math.SQRT2) < 2);
  assert(after(300) < 300 * 4 / Math.SQRT2 + 1); // no more than 12 dB
});

test('forgets the participants after a call', () => {
  const mixer = new Mixer(() => {});
  assert.equal(mixer.voice('steve').number, 1);
  assert.equal(mixer.voice('alex').number, 2);
  mixer.clear();
  assert.deepEqual(mixer.report(), []);
  assert.equal(mixer.voice('alex').number, 1);
});

test('does not count what was said while the bot was away as missing', () => {
  const mixer = new Mixer(() => {});
  const packet = (sequence) => ({ ssrc: 1, sequence, timestamp: sequence * FRAME, payload: Buffer.from([0xf8, 0xff, 0xfe]) });
  mixer.push('steve', packet(1), RATE);
  mixer.reset();
  mixer.push('steve', packet(100), 3 * RATE);
  mixer.push('steve', packet(102), 3 * RATE + 2 * FRAME);
  assert.match(mixer.report()[0], /3 packets, 1 missing/);
});
