# RecordOnDeath

English | [日本語](README_ja.md)

[![Build and tests](https://img.shields.io/github/actions/workflow/status/jukey17/RecordOnDeath/release.yml?branch=main&label=build%20%26%20tests)](https://github.com/jukey17/RecordOnDeath/actions/workflows/release.yml?query=branch%3Amain)
[![Release](https://img.shields.io/github/v/release/jukey17/RecordOnDeath?label=release)](https://github.com/jukey17/RecordOnDeath/releases/latest)
[![Downloads](https://img.shields.io/github/downloads/jukey17/RecordOnDeath/total)](https://github.com/jukey17/RecordOnDeath/releases)
[![Paper 26.4.1](https://img.shields.io/badge/Paper-26.4.1-blue)](https://papermc.io/downloads/paper)
[![Java 25](https://img.shields.io/badge/Java-25-orange)](https://adoptium.net/temurin/releases/?version=25)
[![License: MIT](https://img.shields.io/badge/license-MIT-green)](LICENSE)

A [Paper](https://papermc.io/) plugin that saves a replay of the last moments before every death.

- Everyone who is alive is recorded all the time. Players need no client mod.
- The replay is saved a second after the death, so it shows the death itself. When the player leaves or the server stops earlier, it is saved at that moment.
- It shows about the last minute, also when the player went to another dimension in the meantime.
- Other plugins can wait until the replay is safe before they disconnect the player or stop the server.
- The replays can be [turned into videos](#videos) on the server, also with what was said in a [Discord call](#voice-chat).

The replays can be watched with the client mod [Flashback](https://modrinth.com/project/flashback). The server needs no other plugin.

## Requirements

- Paper 26.4.1 and Java 25. On any other version the plugin turns itself off, because the recording uses the classes of the server itself. Spigot and Folia are not supported.
- About 10 MB of memory for each player with a view distance of 10, more when they travel fast.

## Installation

Download `RecordOnDeath-<version>.jar` from [Releases](https://github.com/jukey17/RecordOnDeath/releases/latest), put it in the server's `plugins/` directory, and start the server.

The replays are written to `plugins/RecordOnDeath/replays/<player>/` and named after the time. The settings are in `plugins/RecordOnDeath/config.yml`; restart the server after changing them.

| Setting | Default | Description |
| --- | --- | --- |
| `seconds` | `60` | How much a replay shows at least before it is saved, from 5 to 600. It is up to 10 seconds longer |
| `replays-per-player` | `50` | The oldest replays of a player beyond this number are deleted. `0` keeps all |
| `voice-url` | | Address of the bot that records the [voice chat](#voice-chat) |

## Limits

- A recording starts when the player joins. A replay goes back no further than that.
- Spectators are not recorded.
- The replays do not contain the player's own menus, inventory and health bar.
- Of the player's own sounds, the common ones are in the replays: footsteps, swimming, falling into water, landing hard, blocks, doors, buttons, buckets and bottles. Rarer ones are missing, such as goat horns, dyeing and waxing. Flashback does not play those of being hurt, dying and eating, but the [videos](#videos) have them.

## Videos

`video/` turns the replays into MP4 videos that show the player from behind, with a thumbnail for each. It runs a real Minecraft client in Docker, without a screen or an account. It needs Linux on an x86-64 machine. A graphics card is optional:

| | [CPU only](#cpu-only) | [With a graphics card](#with-a-graphics-card) |
| --- | --- | --- |
| Meant for | A rented server (VPS) | A server at home |
| Setup | None, this is the default | A driver on the machine, and `RENDER_GPU=1` |
| Free memory | 8 GB | 8 GB |
| Example: a replay of 60 seconds | 3 minutes on 2 cores, 5 GB of memory | 50 seconds on 2 cores with the graphics of an AMD laptop processor, 4 GB of memory |

The examples are from a single machine and a single replay. Yours will differ: the lines with `times:` in the log show how long each step took.

Build the image and make a directory for the videos:

```bash
docker build -t record-on-death-video video
mkdir -p videos
```

Then render the replays with one of these:

```bash
video/render.sh plugins/RecordOnDeath/replays videos                # CPU only
RENDER_GPU=1 video/render.sh plugins/RecordOnDeath/replays videos   # with a graphics card
```

Run the same command again whenever there are new replays, for example with a timer. It renders only what has no video yet: `replays/Steve/x.zip` becomes `videos/Steve/x.mp4` and `x.jpg`. A replay that cannot be rendered gets `x.failed` and is skipped until you add `--retry`.

| Option | Default | Description |
| --- | --- | --- |
| `--camera` | `third` | `third` is behind the player, `first` is what they saw |
| `--back`, `--up`, `--pitch` | `4`, `0.5`, `0` | Blocks behind and above the eyes, and degrees further down, for `third` |
| `--width`, `--height`, `--fps` | `1280`, `720`, `30` | |
| `--bitrate` | `6000000` | Bits per second |
| `--voice-volume`, `--game-volume` | `1`, `1` | Volume of the [voices](#voice-chat) and of the sounds of the game, from 0 to 10. `0.5` is half |
| `--timeout` | `900` | Seconds for one replay |

| Environment variable | Default | Description |
| --- | --- | --- |
| `RENDER_CPUS` | `2`, or `1` on a machine with one core | Cores that the container may use |
| `RENDER_MEMORY` | `8g` | Memory that the container may use |
| `RENDER_GPU` | | `1` to use a graphics card |

- The videos have the sounds of the game, heard from the camera, but no background music. Replays of older versions of the plugin lack the footsteps of the recorded player and the blocks they place or break.
- Dark places are brightened.
- The skins are downloaded from Mojang the first time and kept in `videos/.skins`. The replays are opened without network access.
- The image must be for the same Minecraft version as the server that recorded the replays, currently 26.4.1.
- **Do not publish the image.** It contains Minecraft and Flashback, which may not be redistributed. This repository contains neither; the build downloads them.

### CPU only

The CPU draws every frame, so the time depends on the cores:

- In the example, 1 core took 6 minutes, 2 took 3 and 4 took 2. More than 4 helped little. Set the number with `RENDER_CPUS`.
- `--fps 24` and `--width 960 --height 540` each saved 10 to 20%.
- On a slow machine, raise `--timeout` when replays fail with `exit=5` or `exit=124`.
- `exit=137` means that the memory ran out. Raise `RENDER_MEMORY` if the machine has more. In the example 4 GB were too little, also at a lower resolution.

When Minecraft runs on the same machine, leave enough for it. The container gives way when the CPU is busy, but not when the memory runs out. If the machine has too few cores or too little memory, copy the replays to another one and render them there. It needs only `video/` and the replays, not the server.

### With a graphics card

Cards of AMD and Intel work if the machine has the driver that comes with Linux. It was tested with AMD only. NVIDIA is not supported.

1. Look for the card with `ls /dev/dri`. There must be a `renderD128` or similar. If not, the driver is not loaded, for example because the kernel was started with `nomodeset`.
2. Render with `RENDER_GPU=1`. It stops with a message if there is no card that it can use.
3. Check the line `Using graphics device:` in the log. It has the name of the card. If it says `llvmpipe`, the CPU drew the video.

To choose one of several cards, set `RENDER_GPU` to its path, such as `/dev/dri/renderD129`.

## Voice chat

`voice/` is a bot that records a Discord call. It keeps the last two minutes in memory only. After each death, the plugin puts what was said during the replay into its zip. You hear it in the [videos](#videos), but not when you play the replay in Flashback. Players need nothing. No call is recorded unless you set this up.

**Tell everyone in the call that it is recorded, and get their consent. Whoever gets a replay or a video can hear all of them.**

The bot joins the voice channel only while someone is in it and at least one player is on the Minecraft server. Its status shows what it is doing:

| Status | Meaning |
| --- | --- |
| Offline | Not in the call, nothing is recorded |
| Online, "Recording this call" | In the call |
| Do Not Disturb, "Saving the replay of a death" | In the call, and a replay with the voices is being saved. Shown for about 10 seconds |

It adjusts everyone's voice to roughly the same volume and mixes them into one.

### Setup

1. Create an application in the [Discord Developer Portal](https://discord.com/developers/applications). On the Bot page, click Reset Token to create a token. No privileged intents are needed.
2. Invite the bot to your Discord server by opening `https://discord.com/oauth2/authorize?client_id=<application ID>&scope=bot&permissions=1049600`. This requests View Channel and Connect permissions.
3. Enable Developer Mode in Discord settings, then right-click the voice channel and copy its ID.
4. Create a file named `voice.env` that only you can read, and put these two lines in it.

   ```ini
   DISCORD_TOKEN=<token>
   VOICE_CHANNEL=<channel ID>
   ```

5. Build and run the bot.

   ```bash
   docker build -t record-on-death-voice voice
   docker run -d --restart unless-stopped --name record-on-death-voice --env-file voice.env -p 127.0.0.1:8765:8765 record-on-death-voice
   ```

6. Add `voice-url: http://127.0.0.1:8765/voice` to `plugins/RecordOnDeath/config.yml` and restart the server.

Treat the token like a password. If your Minecraft server also runs in a container, `127.0.0.1` does not reach the bot. Put both containers on the same Docker network and set `voice-url` to `http://record-on-death-voice:8765/voice`.

These settings can be added to `voice.env`:

| Setting | Default | Description |
| --- | --- | --- |
| `VOICE_SECONDS` | `120` | Seconds of audio the bot keeps, from 30 to 900. Keep it well above the length of a replay, which is `seconds` plus 10, or more when the server is slow |
| `VOICE_EXCLUDE` | | User IDs of people who are not recorded, separated by commas |
| `VOICE_DELAY_MS` | `200` | Milliseconds that a voice takes to reach the bot, from 0 to 3000. Raise it if the voices are late in the videos, lower it if they are early |

### Limits

- The bot has no authentication. Any user on the same machine can fetch recent audio, and can make the bot believe that someone plays. Keep the port bound to that machine only, as in the command above.
- Voices of users in `VOICE_EXCLUDE` are still recorded if another person's microphone picks them up.
- The first half second after the bot joins the call is not recorded.
- The bot joins a few seconds after the first player, and leaves after the last one. If the Minecraft server crashes, it leaves within about 30 seconds.
- A change of the status can take up to 5 seconds, because Discord limits how often it may change.
- The plugin and the bot must be from the same version. The bot never joins the call without a plugin that tells it who plays.
- If the bot does not respond within 5 seconds, the replay is saved without voice and a warning is logged on the server.
- In a video, the voices and the sounds of the game end together, so they fit at the death. If the server fell behind during the replay, what was said before that is heard too early by the same time.
- If the bot runs on a different machine, keep both clocks in sync. Any difference between the clocks shifts the voice by that amount.
- Discord does not guarantee that bots can receive voice audio. Changes on Discord's side can break it.

## For other plugins

Get `RecordOnDeath` from the ServicesManager to wait for the replays:

```java
RecordOnDeath replays = Bukkit.getServicesManager().load(RecordOnDeath.class);
replays.whenSettled(player.getUniqueId()).thenRun(() -> player.teleport(target));
replays.whenAllSettled().thenRun(Bukkit::shutdown);
```

Add this to your `paper-plugin.yml`:

```yaml
dependencies:
  server:
    RecordOnDeath:
      load: BEFORE
      required: true
      join-classpath: true
```

## Building

With Java 25, run the following. The jar is written to `build/libs/`. The first build takes a few minutes, because it downloads the server.

```bash
./gradlew build
python3 -m unittest discover -s video/tests   # the tests of video/
(cd voice && npm ci && npm test)              # the tests of voice/, with Node.js 24.17 or later
```

`recorder/` is a library of its own that knows nothing about deaths: `ReplayRecorder` keeps the last moments of any player and saves them on request. The plugin in `src/` decides whom to record and when to save, and its jar contains the library.

To support another version of Minecraft, change `paperApi` and `paperDevBundle` in `gradle.properties`, `api-version` in `paper-plugin.yml` and `ReplayRecorder.MINECRAFT_VERSION`. Then compare the list in `Packets` with what Flashback can play in that version: a single packet that it cannot play makes it fail.

## Releasing

Set `version` in `gradle.properties` to the new version and merge it into `main`.

GitHub Actions then runs the tests and the build, creates a tag such as `v0.1.0`, and publishes a release with the jar and its SHA-256. Nothing is published if the version already has a tag, if it ends in `-SNAPSHOT`, or if the tests fail. Any other version with a hyphen, such as `0.2.0-beta.1`, becomes a pre-release.

## License

[MIT License](LICENSE)
