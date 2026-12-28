#!/usr/bin/env python3
"""Checks that the built plugin starts, keeps running and stops on a real Paper server. No player joins.

    EULA=true scripts/smoke_test.py [--jar JAR]

Build the jar first. Everything is written below build/smoke/: the download, which is kept, and a new directory with
the log for every run. Runs on macOS and Linux.
"""
import argparse
import fcntl
import hashlib
import json
import os
import signal
import socket
import subprocess
import sys
import tempfile
import threading
import time
import urllib.request
import zipfile
from pathlib import Path

# The same as ReplayRecorder.MINECRAFT_VERSION.
VERSION = "26.4.1"
ROOT = Path(__file__).resolve().parent.parent
SMOKE = ROOT / "build" / "smoke"
API = "https://fill.papermc.io/v3/projects/paper/versions/{}/builds/latest"
# For one step. The first start also downloads and patches the game.
TIMEOUT = 180
# The plugin looks at the players every second.
RUN_SECONDS = 3

# A flat world, so that the server starts quickly.
PROPERTIES = """\
server-ip=127.0.0.1
server-port={port}
level-type=minecraft\\:flat
generate-structures=false
view-distance=2
simulation-distance=2
"""


class Failure(Exception):
    pass


def check(condition, message):
    if not condition:
        raise Failure(message)


def fetch(url):
    request = urllib.request.Request(url, headers={"User-Agent": "paper-plugin-smoke-test"})
    with urllib.request.urlopen(request, timeout=60) as response:
        return response.read()


def paper():
    """The jar of the latest build, downloaded and unpacked unless it is there already."""
    download = json.loads(fetch(API.format(VERSION)))["downloads"]["server:default"]
    sha256 = download["checksums"]["sha256"]
    jar = SMOKE / "paper" / VERSION / download["name"]
    jar.parent.mkdir(parents=True, exist_ok=True)
    # Another smoke test may use the same files. Once they are complete, the servers only read them.
    with open(jar.parent / "lock", "w") as lock:
        fcntl.flock(lock, fcntl.LOCK_EX)
        if not jar.exists() or hashlib.sha256(jar.read_bytes()).hexdigest() != sha256:
            data = fetch(download["url"])
            check(hashlib.sha256(data).hexdigest() == sha256, "wrong checksum: " + download["url"])
            jar.write_bytes(data)
        subprocess.run(["java", "-Dpaperclip.patchonly=true", "-DbundlerRepoDir=" + str(jar.parent), "-jar", str(jar)],
                       cwd=jar.parent, stdin=subprocess.DEVNULL, stdout=subprocess.DEVNULL, check=True, timeout=TIMEOUT)
    return jar


def free_port():
    with socket.socket() as s:
        s.bind(("127.0.0.1", 0))
        return s.getsockname()[1]


class Server:
    """One start of the server. Leaving the with block never leaves a process behind."""

    def __init__(self, jar, directory):
        self.lines = []
        self.ended = False
        self.changed = threading.Condition()
        self.log = directory / "server.log"
        self.process = subprocess.Popen(
            ["java", "-Xmx1G", "-Dcom.mojang.eula.agree=true", "-DbundlerRepoDir=" + str(jar.parent),
             "-Dterminal.jline=false", "-Dterminal.ansi=false", "-jar", str(jar), "--nogui"],
            cwd=directory, stdin=subprocess.PIPE, stdout=subprocess.PIPE, stderr=subprocess.STDOUT,
            encoding="utf-8", errors="replace")
        self.reader = threading.Thread(target=self._read, daemon=True)
        self.reader.start()

    def _read(self):
        try:
            with open(self.log, "w", encoding="utf-8") as log:
                for line in self.process.stdout:
                    log.write(line)
                    log.flush()
                    with self.changed:
                        self.lines.append(line.rstrip("\n"))
                        self.changed.notify_all()
        finally:
            with self.changed:
                self.ended = True
                self.changed.notify_all()

    def __enter__(self):
        return self

    def __exit__(self, *_):
        if self.process.poll() is None:
            self.process.kill()
        self.process.wait()
        self.reader.join()

    def has(self, text):
        return any(text in line for line in self.lines)

    def problems(self):
        """The plugin logs nothing above INFO here, and a failed task of it is logged with its name."""
        return [line for line in self.lines if "RecordOnDeath" in line and ("ERROR]" in line or "WARN]" in line)]

    def check_problems(self):
        problems = self.problems()
        check(not problems, problems)

    def wait(self, text):
        with self.changed:
            self.changed.wait_for(lambda: self.has(text) or self.problems() or self.ended, TIMEOUT)
            self.check_problems()
            check(self.has(text), "{} without the line: {}".format("stopped" if self.ended else "timed out", text))

    def stop(self):
        self.process.stdin.write("stop\n")
        self.process.stdin.flush()
        with self.changed:
            check(self.changed.wait_for(lambda: self.ended, TIMEOUT), "does not stop")
        code = self.process.wait(TIMEOUT)
        self.check_problems()
        check(code == 0, "exit code {}".format(code))


def scenario(jar, plugin, directory):
    (directory / "plugins").mkdir()
    (directory / "plugins" / plugin.name).write_bytes(plugin.read_bytes())
    (directory / "server.properties").write_text(PROPERTIES.format(port=free_port()))
    with Server(jar, directory) as server:
        server.wait("Done (")
        check(server.has("Enabling RecordOnDeath v"), "the plugin was not enabled")
        time.sleep(RUN_SECONDS)
        server.check_problems()
        # It turns itself off on a server that it cannot record.
        check(not server.has("Disabling RecordOnDeath"), "the plugin has turned itself off")
        server.stop()
        check(server.has("Disabling RecordOnDeath v"), "the plugin was not disabled")
    with zipfile.ZipFile(plugin) as content:
        default = content.read("config.yml")
    check((directory / "plugins" / "RecordOnDeath" / "config.yml").read_bytes() == default, "config.yml is not the default one")


def main():
    parser = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    parser.add_argument("--jar", type=Path, help="the plugin; by default the jar in build/libs/")
    args = parser.parse_args()
    if os.environ.get("EULA") != "true":
        sys.exit("Set EULA=true if you agree to the Minecraft EULA: https://aka.ms/MinecraftEULA")
    if args.jar is None:
        properties = dict(line.split("=", 1) for line in (ROOT / "gradle.properties").read_text().splitlines() if "=" in line)
        args.jar = ROOT / "build" / "libs" / "RecordOnDeath-{}.jar".format(properties["version"])
    if not args.jar.is_file():
        sys.exit("{} is missing; run ./gradlew build".format(args.jar))
    signal.signal(signal.SIGTERM, signal.default_int_handler)
    start = time.monotonic()
    directory = ""
    try:
        jar = paper()
        (SMOKE / "runs").mkdir(parents=True, exist_ok=True)
        directory = Path(tempfile.mkdtemp(prefix=time.strftime("%Y%m%d-%H%M%S-"), dir=SMOKE / "runs"))
        scenario(jar, args.jar, directory)
        result = "PASS"
    except KeyboardInterrupt:
        sys.exit("interrupted")
    except Exception as e:
        result = "FAIL {}: {}".format(type(e).__name__, e)
    print("{} {} ({:.0f} s) {}".format(VERSION, result, time.monotonic() - start, directory))
    sys.exit(0 if result == "PASS" else 1)


if __name__ == "__main__":
    main()
