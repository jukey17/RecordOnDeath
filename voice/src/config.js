const ID = /^\d{17,20}$/;

/** Reads the settings from environment variables. Throws an error with a message for the user. */
export function readConfig(env) {
  const number = (name, fallback, min, max) => {
    const text = env[name]?.trim() || String(fallback);
    const value = Number(text);
    if (!/^\d+$/.test(text) || value < min || value > max) {
      throw new Error(`${name} must be a whole number from ${min} to ${max}`);
    }
    return value;
  };
  const token = env.DISCORD_TOKEN?.trim();
  if (!token) throw new Error('DISCORD_TOKEN is missing: set it to the token of the bot');
  const channel = env.VOICE_CHANNEL?.trim() ?? '';
  if (!ID.test(channel)) throw new Error('VOICE_CHANNEL must be the ID of a voice channel');
  const exclude = (env.VOICE_EXCLUDE ?? '').split(',').map((id) => id.trim()).filter(Boolean);
  if (!exclude.every((id) => ID.test(id))) {
    throw new Error('VOICE_EXCLUDE must be a list of user IDs, separated by commas');
  }
  return {
    token,
    channel,
    exclude: new Set(exclude),
    seconds: number('VOICE_SECONDS', 120, 30, 900),
    delay: number('VOICE_DELAY_MS', 200, 0, 3000),
    host: env.VOICE_HOST?.trim() || '127.0.0.1',
    port: number('VOICE_PORT', 8765, 1, 65535),
  };
}
