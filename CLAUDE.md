# RecordOnDeath

A Paper plugin. README.md describes the behavior; README_ja.md is its Japanese translation, so change both together.

## Verification

Run all of these before every commit. They need Java 25, Python 3.9+, [ShellCheck](https://www.shellcheck.net/) and network access, and run on macOS and Linux. The first three do not depend on each other and can run at the same time; the last one needs the jar of the first.

```bash
./gradlew build
python3 -m unittest discover -s video/tests
shellcheck video/*.sh
EULA=true scripts/smoke_test.py
```

- `./gradlew build` compiles with warnings as errors and runs the unit tests of the plugin and of `recorder/`. Success: `BUILD SUCCESSFUL`.
- The Python tests cover the scripts in `video/`, without Docker. Success: `OK`.
- `shellcheck` prints nothing on success.
- `scripts/smoke_test.py` runs the built jar on a real Paper server with up to 1 GB of heap: the plugin is enabled, stays enabled, logs no warning or error, and the server stops cleanly. Success: `PASS` and exit code 0. When it fails, it prints the reason and the directory of the server below `build/smoke/runs/`, which has `server.log`. `EULA=true` states that you agree to the [Minecraft EULA](https://aka.ms/MinecraftEULA).

CI runs the first three only. "Building" in README.md lists what to change for another version of Minecraft; change `VERSION` in the smoke test, too.

### With a real player

No player joins in the smoke test, so **no check above records anything on a server**. After a change to `recorder/`, or to when a replay is saved, also check it with a Minecraft client that has [Flashback](https://modrinth.com/project/flashback):

1. Create a directory below `build/`, put a Paper jar in it, the built plugin in `plugins/`, and `server-ip=127.0.0.1` in `server.properties`.
2. Start the server there with `java -Dcom.mojang.eula.agree=true -jar <paper jar> --nogui`, join `127.0.0.1`, move around for some seconds and run `kill <player>` in the server console.
3. Success is: a zip appears in `plugins/RecordOnDeath/replays/<player>/` about a second later, the log has no warning of the plugin, and Flashback plays the replay up to and including the death.
4. Respawn, run `kill <player>` again and `stop` at once. Success is: there is a second zip, and Flashback plays it.

### Videos

The Python tests start neither Docker nor Minecraft. After a change to anything in `video/` except its tests, also render a replay from the steps above as described under "Videos" in README.md. Success: exit code 0, and an MP4 that shows the death. This needs an x86-64 machine. Never publish the image.

If one of these cannot be done, say so in the pull request.

## Releases

A push to `main` publishes a release when `version` in `gradle.properties` has no tag yet and does not end in `-SNAPSHOT`. Change `version` only to release.
