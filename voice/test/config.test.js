import assert from 'node:assert/strict';
import { test } from 'node:test';
import { readConfig } from '../src/config.js';

const env = { DISCORD_TOKEN: 'secret', VOICE_CHANNEL: '123456789012345678' };

test('defaults listen on this machine only', () => {
  const config = readConfig(env);
  assert.equal(config.host, '127.0.0.1');
  assert.equal(config.port, 8765);
  assert.equal(config.seconds, 120);
  assert.equal(config.exclude.size, 0);
});

test('reads every setting', () => {
  const config = readConfig({
    ...env, VOICE_SECONDS: '700', VOICE_DELAY_MS: '0', VOICE_HOST: '0.0.0.0', VOICE_PORT: '80',
    VOICE_EXCLUDE: '111111111111111111, 222222222222222222,',
  });
  assert.deepEqual([config.seconds, config.delay, config.host, config.port], [700, 0, '0.0.0.0', 80]);
  assert.deepEqual([...config.exclude], ['111111111111111111', '222222222222222222']);
});

test('names the setting that is wrong, but not the token', () => {
  for (const [name, value] of [['DISCORD_TOKEN', ''], ['VOICE_CHANNEL', 'General'], ['VOICE_SECONDS', '10'],
    ['VOICE_SECONDS', '1e2'], ['VOICE_DELAY_MS', '-1'], ['VOICE_PORT', '65536'], ['VOICE_EXCLUDE', 'Steve']]) {
    assert.throws(() => readConfig({ ...env, [name]: value }), (error) =>
      error.message.includes(name) && !error.message.includes('secret'));
  }
});
