import { createServer } from 'node:http';
import { setTimeout as sleep } from 'node:timers/promises';
import { RATE } from './audio.js';
import { encodeOgg } from './ogg.js';

/** A request may be about the immediate future, for example if the clock of the caller is a bit ahead. */
const AHEAD = 5_000;
const PATIENCE = 10_000;
/**
 * An IP address, or a name that only exists on this machine or in its network. A web page can point a public name at
 * this machine to read the answers in a browser, but then the browser sends that name.
 */
const LOCAL = /^(\[[\da-f:.]+\]|[\d.]+|[\w-]+|[\w.-]+\.internal)(:\d+)?$/i;

/**
 * Hands out parts of the history: GET /voice?from=<ms>&to=<ms>, both in milliseconds since 1970.
 * Takes how many players are on the Minecraft server: PUT /players?online=<number>. A web page cannot send that,
 * because the browser asks for permission first.
 *
 * @param position converts such a time to the position of what was said then
 * @param players is told the number of players
 * @param saving is called when a voice is handed out
 */
export function createVoiceServer({ history, position, players, saving, log }) {
  async function voice(query, gone) {
    const [from, to] = ['from', 'to'].map((name) => (/^\d{1,15}$/.test(query.get(name) ?? '') ? Number(query.get(name)) : NaN));
    if (!(from < to)) return [400, 'from and to must be milliseconds since 1970, and from must be earlier'];
    const length = Math.round(((to - from) * RATE) / 1000);
    if (length > history.length) return [400, `at most ${history.length / RATE} seconds are kept`];
    if (to > Date.now() + AHEAD) return [400, 'to is in the future'];

    const start = Math.round(position(from));
    const deadline = performance.now() + PATIENCE;
    while (history.end < start + length) {
      if (gone()) return [499];
      if (performance.now() > deadline) return [503, 'the recording is stuck'];
      await sleep(20);
    }
    const part = history.slice(start, start + length);
    if (!part) return [410, 'this is older than what is kept'];
    if (part.voice) {
      saving();
      return [200, await encodeOgg(part.pcm)];
    }
    return part.absent ? [503, 'the bot was not in the call'] : [204];
  }

  function online(query) {
    const number = query.get('online') ?? '';
    if (!/^\d{1,6}$/.test(number)) return [400, 'online must be the number of players'];
    players.set(Number(number));
    return [204];
  }

  const paths = {
    '/voice': { method: 'GET', answer: voice },
    '/players': { method: 'PUT', answer: online },
  };

  return createServer(async (request, response) => {
    let status, body, path;
    try {
      const url = new URL(request.url, 'http://localhost');
      if (!LOCAL.test(request.headers.host ?? '')) [status, body] = [403, 'use an IP address or a local name'];
      else if (!(path = Object.hasOwn(paths, url.pathname) && paths[url.pathname])) [status, body] = [404, 'not found'];
      else if (request.method !== path.method) [status, body] = [405, `only ${path.method}`];
      else [status, body] = await path.answer(url.searchParams, () => response.destroyed);
    } catch (error) {
      log(`request failed: ${error.message}`);
      [status, body] = [500, 'internal error'];
    }
    if (response.destroyed) return;
    response.setHeader('Cache-Control', 'no-store');
    if (status === 405) response.setHeader('Allow', path.method);
    if (body) response.setHeader('Content-Type', Buffer.isBuffer(body) ? 'audio/ogg' : 'text/plain');
    response.writeHead(status).end(typeof body === 'string' ? `${body}\n` : body);
  });
}
