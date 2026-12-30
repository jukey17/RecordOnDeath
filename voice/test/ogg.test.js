import opus from '@discordjs/opus';
import assert from 'node:assert/strict';
import { test } from 'node:test';
import { RATE } from '../src/audio.js';
import { encodeOgg } from '../src/ogg.js';
import { share, tone } from './sound.js';

function decode(ogg) {
  const packets = [];
  let granule, flags;
  for (let at = 0; at < ogg.length;) {
    assert.equal(ogg.toString('latin1', at, at + 4), 'OggS');
    flags = ogg[at + 5];
    granule = Number(ogg.readBigUInt64LE(at + 6));
    const sizes = ogg.subarray(at + 27, at + 27 + ogg[at + 26]);
    let start = at + 27 + sizes.length, size = 0;
    for (const segment of sizes) {
      size += segment;
      if (segment === 255) continue;
      packets.push(ogg.subarray(start, start + size));
      start += size;
      size = 0;
    }
    at = start;
  }
  assert.equal(flags, 4);
  const [head, tags, ...audio] = packets;
  assert.equal(head.toString('latin1', 0, 8), 'OpusHead');
  assert.equal(tags.toString('latin1', 0, 8), 'OpusTags');
  const decoder = new opus.OpusEncoder(RATE, 1);
  const bytes = Buffer.concat(audio.map((packet) => decoder.decode(packet)));
  const pcm = new Int16Array(bytes.buffer.slice(bytes.byteOffset, bytes.byteOffset + bytes.length));
  return pcm.slice(head.readUInt16LE(10), granule);
}

test('has exactly the length and the position of the samples', async () => {
  for (const length of [1, 960, 3 * RATE + 7]) assert.equal(decode(await encodeOgg(new Int16Array(length))).length, length);

  const pcm = new Int16Array(3 * RATE + 7);
  pcm.set(tone(1000, RATE), RATE);
  const decoded = decode(await encodeOgg(pcm));
  const onset = decoded.findIndex((sample) => Math.abs(sample) > 2000);
  assert(Math.abs(onset - RATE) < 48, `onset ${onset}`);
  assert(share(decoded, 1.9 * RATE, 1000) > 0.9);
  assert.equal(share(decoded, 2.1 * RATE, 1000), 0);
});
