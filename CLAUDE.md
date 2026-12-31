# RecordOnDeath

A Paper plugin. README.md describes the behavior; README_ja.md is its Japanese translation, so change both together.

## Verification

Run all of these before every commit. They need Java 25, Python 3.9+, Node.js 24.17+, [ShellCheck](https://www.shellcheck.net/) and network access, and run on macOS and Linux. The first four do not depend on each other and can run at the same time; the last one needs the jar of the first.

```bash
./gradlew build
python3 -m unittest discover -s video/tests
shellcheck video/*.sh
(cd voice && npm ci && npm test)
EULA=true scripts/smoke_test.py
```

- `./gradlew build` compiles with warnings as errors and runs the unit tests of the plugin and of `recorder/`. Success: `BUILD SUCCESSFUL`.
- The Python tests cover the scripts in `video/`, without Docker. Success: `OK`.
- `shellcheck` prints nothing on success.
- The tests in `voice/` cover the voice bot, without Discord. Success: `fail 0`.
- `scripts/smoke_test.py` runs the built jar on a real Paper server with up to 1 GB of heap: the plugin is enabled, stays enabled, logs no warning or error, and the server stops cleanly. Success: `PASS` and exit code 0. When it fails, it prints the reason and the directory of the server below `build/smoke/runs/`, which has `server.log`. `EULA=true` states that you agree to the [Minecraft EULA](https://aka.ms/MinecraftEULA).

CI runs the first four only. "Building" in README.md lists what to change for another version of Minecraft; change `VERSION` in the smoke test, too.

### With a real player

No player joins in the smoke test, so **no check above records anything on a server**. After a change to `recorder/`, or to when a replay is saved, also check it with a Minecraft client that has [Flashback](https://modrinth.com/project/flashback):

1. Create a directory below `build/`, put a Paper jar in it, the built plugin in `plugins/`, and `server-ip=127.0.0.1` and `white-list=false` in `server.properties`.
2. Start the server there with `java -Dcom.mojang.eula.agree=true -jar <paper jar> --nogui`, join `127.0.0.1`, move around for some seconds and run `kill <player>` in the server console.
3. Success is: a zip appears in `plugins/RecordOnDeath/replays/<player>/` about a second later, the log has no warning of the plugin, and Flashback plays the replay up to and including the death.
4. Respawn, run `kill <player>` again and `stop` at once. Success is: there is a second zip, and Flashback plays it.

After a change to how the voice chat gets into the replays, also do this while you talk in a call with the bot, see "Voice" below. **Everyone in it must agree to the recording first.**

1. Set `voice-url: http://127.0.0.1:8765/voice` in `plugins/RecordOnDeath/config.yml` and do steps 2 to 4 above. Success is: the bot joins the call when you join the server and leaves when you leave or the server stops, and each zip also has `voice.json` and `voice.ogg`, which ends with what was said about a second after the death, or when the server stopped.
2. Stop the bot and do steps 2 and 3 above. Success is: the log has one warning that the bot does not know who plays and one that the replay has no voice chat, and the zip is there without the two files.
3. Delete the replays.

### Videos

The Python tests start neither Docker nor Minecraft. After a change to anything in `video/` except its tests, also render a replay from the steps above as described under "Videos" in README.md. Success: exit code 0, and an MP4 that shows the death. This needs an x86-64 machine. Never publish the image.

After a change to how the voice chat gets into the videos, render a replay of someone who talked with a second person while they died. Success: the log has a line with `voice:`, and everyone is heard, in time with the picture and along with the sounds of the game.

### Voice

The tests in `voice/` start neither Docker nor a call. After a change to anything in `voice/` except its tests, also check it in a Discord call. **Everyone in it must agree to the recording first.**

1. Build the image with `docker build -t record-on-death-voice voice` and start it as described at the top of `voice/Dockerfile`. The bot needs the permissions View Channel and Connect.
2. Join the voice channel. Success is: the bot stays away and looks offline. Then tell it every 10 seconds that someone plays: `while curl -fsX PUT 'http://127.0.0.1:8765/players?online=1'; do sleep 10; done`. Success is: the bot joins within a second or so, is online, and its status is "Recording this call".
3. Talk with a second person for a minute and get the last 20 seconds: `now=$(($(date +%s) * 1000)); curl -fo call.ogg "http://127.0.0.1:8765/voice?from=$((now - 20000))&to=$now"`. Success is: it is 20 seconds long, and everyone is heard without gaps and about equally loud. The bot shows "Saving the replay of a death" and Do Not Disturb for about 10 seconds.
4. Disconnect the bot in Discord. Success is: it is back within about 5 seconds, and step 3 works again.
5. Leave the call with everyone. Success is: the bot leaves, looks offline within about 5 seconds, and its log has a line with few missing packets for each participant.
6. Join again, and stop the loop of step 2 once the bot is there. Success is: the bot leaves within about 30 seconds.
7. Delete `call.ogg`.

If one of these cannot be done, say so in the pull request.

## Releases

A push to `main` publishes a release when `version` in `gradle.properties` has no tag yet and does not end in `-SNAPSHOT`. Change `version` only to release.
