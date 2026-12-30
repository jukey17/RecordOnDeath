import { ActivityType, Client, Events, GatewayIntentBits } from 'discord.js';
import { RATE } from './audio.js';
import { Call } from './call.js';
import { readConfig } from './config.js';
import { Failures } from './failures.js';
import { History } from './history.js';
import { LAG, Mixer } from './mixer.js';
import { createVoiceServer } from './server.js';

const log = (text) => console.log(`${new Date().toISOString()} ${text}`);
function fail(message) {
  log(message);
  process.exit(1);
}

let config;
try {
  config = readConfig(process.env);
} catch (error) {
  fail(error.message);
}
delete process.env.DISCORD_TOKEN;

const zero = performance.now();
const now = () => ((performance.now() - zero) * RATE) / 1000;
const history = new History(config.seconds);
const failures = new Failures();
let call = null;
const mixer = new Mixer((pcm) => history.write(pcm, call.state));

const client = new Client({ intents: [GatewayIntentBits.Guilds, GatewayIntentBits.GuildVoiceStates] });
client.on(Events.Error, (error) => log(`Discord: ${error.message}`));
let shown = null;
client.on(Events.ShardReady, () => { shown = null; }); // a new session starts without a status
const ready = new Promise((resolve) => client.once(Events.ClientReady, resolve));
await client.login(config.token).catch((error) => fail(`cannot log in: ${error.message}`));
await ready;
const channel = await client.channels.fetch(config.channel).catch(() => null);
if (!channel?.isVoiceBased()) {
  fail('the bot does not see the voice channel: check VOICE_CHANNEL, the invitation and the permission View Channel');
}
call = new Call({ channel, exclude: config.exclude, mixer, failures, now, log });

function update() {
  call.update();
  if (call.recording === shown) return;
  shown = call.recording;
  client.user.setPresence({
    activities: shown ? [{ type: ActivityType.Custom, name: 'recording', state: 'Recording this call' }] : [],
  });
}
mixer.render(now() - LAG);
setInterval(() => mixer.render(now() - LAG), 20);
setInterval(update, 500);
setInterval(() => {
  const text = failures.take();
  if (text) log(text);
}, 60_000);

const server = createVoiceServer({
  history,
  // Uses the current time of the wall clock, which may have been set since the start.
  position: (time) => ((time + config.delay - Date.now() + performance.now() - zero) * RATE) / 1000,
  log,
});
server.on('error', (error) => fail(`cannot listen: ${error.message}`));
server.listen(config.port, config.host, () => log(`ready, listening on ${config.host}:${config.port}`));

for (const signal of ['SIGINT', 'SIGTERM']) {
  process.on(signal, () => {
    const text = failures.take();
    if (text) log(text);
    call.leave();
    client.destroy().finally(() => process.exit(0));
  });
}
