import opus from '@discordjs/opus';
import { randomBytes } from 'node:crypto';
import { FRAME, RATE } from './audio.js';

/** Samples that the encoder of libopus adds in front, at 48 kHz. Players drop them again. */
const PRE_SKIP = 312;
const BITRATE = 64_000;
const PACKETS_PER_PAGE = 40; // a page has at most 255 segments, and a packet at this bit rate takes a few
const FIRST = 2;
const LAST = 4;

const CRC = Uint32Array.from({ length: 256 }, (_, n) => {
  let value = n << 24;
  for (let bit = 0; bit < 8; bit++) value = value & 0x80000000 ? (value << 1) ^ 0x04c11db7 : value << 1;
  return value >>> 0;
});

function crc(bytes) {
  let value = 0;
  for (const byte of bytes) value = (value << 8) ^ CRC[(value >>> 24) ^ byte];
  return value >>> 0;
}

function page(serial, sequence, flags, granule, packets) {
  const segments = packets.flatMap(({ length }) => [...Array(Math.floor(length / 255)).fill(255), length % 255]);
  const header = Buffer.alloc(27);
  header.write('OggS');
  header[5] = flags;
  header.writeBigUInt64LE(BigInt(granule), 6);
  serial.copy(header, 14);
  header.writeUInt32LE(sequence, 18);
  header[26] = segments.length;
  const bytes = Buffer.concat([header, Buffer.from(segments), ...packets]);
  bytes.writeUInt32LE(crc(bytes), 22);
  return bytes;
}

/** Encodes samples as Ogg Opus (RFC 7845) of exactly the same length. */
export async function encodeOgg(pcm) {
  const head = Buffer.alloc(19);
  head.write('OpusHead');
  head[8] = 1; // version
  head[9] = 1; // channels
  head.writeUInt16LE(PRE_SKIP, 10);
  head.writeUInt32LE(RATE, 12);
  const vendor = Buffer.from('RecordOnDeath');
  const tags = Buffer.alloc(16 + vendor.length);
  tags.write('OpusTags');
  tags.writeUInt32LE(vendor.length, 8);
  vendor.copy(tags, 12);

  const serial = randomBytes(4);
  const pages = [page(serial, 0, FIRST, 0, [head]), page(serial, 1, 0, 0, [tags])];
  const encoder = new opus.OpusEncoder(RATE, 1);
  encoder.setBitrate(BITRATE);
  const total = pcm.length + PRE_SKIP;
  const frames = Math.ceil(total / FRAME);
  for (let n = 0; n < frames; n += PACKETS_PER_PAGE) {
    const packets = [];
    for (let i = n; i < Math.min(n + PACKETS_PER_PAGE, frames); i++) {
      const frame = new Int16Array(FRAME);
      frame.set(pcm.subarray(i * FRAME, (i + 1) * FRAME));
      packets.push(encoder.encode(Buffer.from(frame.buffer)));
    }
    const done = n + packets.length;
    pages.push(page(serial, pages.length, done === frames ? LAST : 0, Math.min(done * FRAME, total), packets));
    await new Promise(setImmediate); // the call goes on meanwhile
  }
  return Buffer.concat(pages);
}
