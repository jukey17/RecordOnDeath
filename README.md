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
- The replays can be [turned into videos](#videos) on the server.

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

## Limits

- A recording starts when the player joins. A replay goes back no further than that.
- Spectators are not recorded.
- The replays do not contain the player's own menus, inventory and health bar.
- Of the player's own sounds, the common ones are in the replays: footsteps, swimming, falling into water, landing hard, blocks, doors, buttons, buckets and bottles. Rarer ones are missing, such as goat horns, dyeing and waxing. Flashback does not play those of being hurt, dying and eating, but the [videos](#videos) have them.

## Videos

`video/` turns the replays into MP4 videos that show the player from behind, with a thumbnail for each. It runs a real Minecraft client in Docker, without a graphics card or an account. This needs an x86-64 machine with 8 GB of free memory, and about 3 minutes for a replay of 60 seconds on 2 cores.

```bash
docker build -t record-on-death-video video
mkdir -p videos
video/render.sh plugins/RecordOnDeath/replays videos
```

Run the last command again whenever there are new replays, for example with a timer. It renders only what has no video yet: `replays/Steve/x.zip` becomes `videos/Steve/x.mp4` and `x.jpg`. A replay that cannot be rendered gets `x.failed` and is skipped until you add `--retry`.

| Option | Default | Description |
| --- | --- | --- |
| `--camera` | `third` | `third` is behind the player, `first` is what they saw |
| `--back`, `--up`, `--pitch` | `4`, `0.5`, `0` | Blocks behind and above the eyes, and degrees further down, for `third` |
| `--width`, `--height`, `--fps` | `1280`, `720`, `30` | |
| `--bitrate` | `6000000` | Bits per second |
| `--timeout` | `900` | Seconds for one replay |

The environment variables `RENDER_CPUS` (`2`) and `RENDER_MEMORY` (`8g`) set the limits of the container.

To make it faster:

- Allow more cores with `RENDER_CPUS`: 4 cores take about 2 minutes instead of 3. More than 4 help little.
- Draw less with `--fps 24` or `--width 960 --height 540`. Each saves 10 to 20%.
- Draw with a graphics card of AMD or Intel: set `RENDER_GPU` to its render node, such as `/dev/dri/renderD128`. With one built into an AMD processor, the replay takes less than a minute on 2 cores. Intel is not tested. The log says `Using graphics device: llvmpipe` when the CPU draws nevertheless.

The log also has the time that each step took, in the lines with `times:`.

- The videos have the sounds of the game, heard from the camera, but no background music. Replays of older versions of the plugin lack the footsteps of the recorded player and the blocks they place or break.
- Dark places are brightened.
- The skins are downloaded from Mojang the first time and kept in `videos/.skins`. The replays are opened without network access.
- The image must be for the same Minecraft version as the server that recorded the replays, currently 26.4.1.
- **Do not publish the image.** It contains Minecraft and Flashback, which may not be redistributed. This repository contains neither; the build downloads them.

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
```

`recorder/` is a library of its own that knows nothing about deaths: `ReplayRecorder` keeps the last moments of any player and saves them on request. The plugin in `src/` decides whom to record and when to save, and its jar contains the library.

To support another version of Minecraft, change `paperApi` and `paperDevBundle` in `gradle.properties`, `api-version` in `paper-plugin.yml` and `ReplayRecorder.MINECRAFT_VERSION`. Then compare the list in `Packets` with what Flashback can play in that version: a single packet that it cannot play makes it fail.

## Releasing

Set `version` in `gradle.properties` to the new version and merge it into `main`.

GitHub Actions then runs the tests and the build, creates a tag such as `v0.1.0`, and publishes a release with the jar and its SHA-256. Nothing is published if the version already has a tag, if it ends in `-SNAPSHOT`, or if the tests fail. Any other version with a hyphen, such as `0.2.0-beta.1`, becomes a pre-release.

## License

[MIT License](LICENSE)
