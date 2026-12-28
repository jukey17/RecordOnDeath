#!/usr/bin/env python3
"""Fetch and start a Fabric Minecraft client for rendering one replay, without an account.

  launch.py fetch --cache DIR [--os linux|osx]
      Download the client, its libraries and assets, Fabric Loader and the locked mods into DIR,
      checking every file against a hash. Only hosts in ALLOWED_HOSTS are contacted.
  launch.py run --cache DIR --game-dir DIR --java PATH --mod JAR [--os ...] [-- JVM_PROPERTY ...]
      Start the client from DIR without any network access. Extra arguments after -- must be -D
      system properties and are passed to the JVM. The exit code is the client's.

Exit codes of the script itself: 2 usage or environment error, 1 fetch or verification failure.
"""
import argparse
import hashlib
import json
import os
from pathlib import Path
import platform
import shutil
import subprocess
import sys
import tempfile
import urllib.parse
import urllib.request
import zipfile

HERE = Path(__file__).resolve().parent
LOCK = HERE / 'fetch.json'
ALLOWED_HOSTS = {
    'piston-meta.mojang.com', 'piston-data.mojang.com', 'libraries.minecraft.net',
    'resources.download.minecraft.net', 'maven.fabricmc.net', 'cdn.modrinth.com',
}
USER_AGENT = 'record-on-death-video/0.1'
# The background music is not in the videos, because a replay does not say what was playing. It is more than half of the assets.
SKIPPED_ASSET_PREFIXES = ('minecraft/sounds/music/',)
OFFLINE_NAME = 'ReplayRender'
OFFLINE_UUID = '00000000-0000-4000-8000-000000000000'
HASHES = {40: 'sha1', 64: 'sha256', 128: 'sha512'}


class FetchError(Exception):
    pass


def warn(message):
    print(f'launch: {message}', file=sys.stderr)


def check_url(url):
    parsed = urllib.parse.urlsplit(url)
    if parsed.scheme != 'https' or parsed.hostname not in ALLOWED_HOSTS:
        raise FetchError(f'host not allowed: {url}')
    return url


def digest(path, algorithm):
    h = hashlib.new(algorithm)
    with open(path, 'rb') as f:
        for block in iter(lambda: f.read(1 << 20), b''):
            h.update(block)
    return h.hexdigest()


def verified(path, expected):
    algorithm = HASHES.get(len(expected))
    if algorithm is None:
        raise FetchError(f'unknown hash length for {path}')
    return path.is_file() and digest(path, algorithm) == expected


class _AllowlistRedirect(urllib.request.HTTPRedirectHandler):
    """Check every redirect target before it is requested."""

    def redirect_request(self, req, fp, code, msg, headers, newurl):
        check_url(newurl)
        return super().redirect_request(req, fp, code, msg, headers, newurl)


def _open(request):
    return urllib.request.build_opener(_AllowlistRedirect).open(request, timeout=60)


def download(url, path, expected):
    """Download url to path unless a file with the expected hash is already there."""
    if verified(path, expected):
        return path
    check_url(url)
    path.parent.mkdir(parents=True, exist_ok=True)
    fd, temp = tempfile.mkstemp(dir=path.parent, prefix='.part-')
    try:
        with os.fdopen(fd, 'wb') as out:
            request = urllib.request.Request(url, headers={'User-Agent': USER_AGENT})
            with _open(request) as response:
                check_url(response.url)
                shutil.copyfileobj(response, out)
        if not verified(Path(temp), expected):
            raise FetchError(f'hash mismatch: {url}')
        os.replace(temp, path)
    finally:
        if os.path.exists(temp):
            os.unlink(temp)
    return path


def rule_allows(rules, os_name, features=None):
    """Mojang library/argument rules: disallowed unless the last matching rule allows."""
    if not rules:
        return True
    features = features or {}
    allowed = False
    for rule in rules:
        when = rule.get('os', {})
        if 'name' in when and when['name'] != os_name:
            continue
        # 'arch: x86' means a 32-bit JVM; we only run 64-bit ones.
        if when.get('arch') == 'x86':
            continue
        if 'versionRange' in when:
            continue
        if any(features.get(name) != value for name, value in rule.get('features', {}).items()):
            continue
        allowed = rule['action'] == 'allow'
    return allowed


def maven_path(name):
    parts = name.split(':')
    if len(parts) not in (3, 4):
        raise FetchError(f'bad maven name: {name}')
    group, artifact, version = parts[:3]
    classifier = f'-{parts[3]}' if len(parts) == 4 else ''
    return f"{group.replace('.', '/')}/{artifact}/{version}/{artifact}-{version}{classifier}.jar"


def library_key(name):
    """group:artifact[:classifier], so Fabric's copy of a library replaces Mojang's."""
    parts = name.split(':')
    return ':'.join(parts[:2] + parts[3:])


def libraries(version, fabric, os_name):
    """(relative path, url, hash) for the classpath: Fabric's first, then Mojang's not overridden."""
    entries = []
    seen = set()
    for lib in fabric['libraries']:
        expected = lib.get('sha256') or lib.get('sha1')
        if not expected:
            raise FetchError(f'no hash for {lib["name"]}')
        path = maven_path(lib['name'])
        entries.append((path, lib['url'].rstrip('/') + '/' + path, expected))
        seen.add(library_key(lib['name']))
    for lib in version['libraries']:
        if not rule_allows(lib.get('rules'), os_name):
            continue
        if library_key(lib['name']) in seen:
            continue
        artifact = lib.get('downloads', {}).get('artifact')
        if artifact is None:
            raise FetchError(f'no artifact for {lib["name"]}')
        entries.append((artifact['path'], artifact['url'], artifact['sha1']))
        seen.add(library_key(lib['name']))
    return entries


def load_lock(lock_path=LOCK):
    with open(lock_path) as f:
        lock = json.load(f)
    with open(lock_path.parent / lock['fabric_profile']) as f:
        fabric = json.load(f)
    if fabric.get('inheritsFrom') != lock['minecraft']['version']:
        raise FetchError('Fabric profile is for another Minecraft version')
    return lock, fabric


def version_json(cache, lock):
    minecraft = lock['minecraft']
    path = download(minecraft['url'], cache / 'versions' / f"{minecraft['version']}.json", minecraft['sha1'])
    with open(path) as f:
        return json.load(f)


def fetch(cache, os_name, lock_path=LOCK):
    lock, fabric = load_lock(lock_path)
    version = version_json(cache, lock)
    client = version['downloads']['client']
    download(client['url'], cache / 'versions' / f"{lock['minecraft']['version']}.jar", client['sha1'])
    for path, url, expected in libraries(version, fabric, os_name):
        download(url, cache / 'libraries' / path, expected)
    index = version['assetIndex']
    index_path = download(index['url'], cache / 'assets' / 'indexes' / f"{index['id']}.json", index['sha1'])
    with open(index_path) as f:
        objects = json.load(f)['objects']
    for name, entry in sorted(objects.items()):
        if name.startswith(SKIPPED_ASSET_PREFIXES):
            continue
        h = entry['hash']
        download(f'https://resources.download.minecraft.net/{h[:2]}/{h}', cache / 'assets' / 'objects' / h[:2] / h, h)
    for mod in lock['mods']:
        download(mod['url'], cache / 'mods' / f"{mod['name']}.jar", mod['sha512'])


def substitute(value, variables):
    for key, replacement in variables.items():
        value = value.replace('${' + key + '}', replacement)
    if '${' in value:
        raise FetchError(f'unknown placeholder in {value}')
    return value


def arguments(entries, os_name, variables, features):
    result = []
    for entry in entries:
        if isinstance(entry, str):
            result.append(substitute(entry, variables))
            continue
        if not rule_allows(entry.get('rules'), os_name, features):
            continue
        values = entry['value'] if isinstance(entry['value'], list) else [entry['value']]
        result.extend(substitute(v, variables) for v in values)
    return result


def command(cache, game_dir, java, os_name, properties, lock_path=LOCK, width=1280, height=720):
    """The client's command line. Verifies every jar on the classpath before returning."""
    lock, fabric = load_lock(lock_path)
    minecraft = lock['minecraft']
    version_path = cache / 'versions' / f"{minecraft['version']}.json"
    if not verified(version_path, minecraft['sha1']):
        raise FetchError('version json missing or changed; run fetch')
    with open(version_path) as f:
        version = json.load(f)
    classpath = []
    for path, _url, expected in libraries(version, fabric, os_name):
        full = cache / 'libraries' / path
        if not verified(full, expected):
            raise FetchError(f'library missing or changed: {path}; run fetch')
        classpath.append(str(full))
    client = cache / 'versions' / f"{minecraft['version']}.jar"
    if not verified(client, version['downloads']['client']['sha1']):
        raise FetchError('client jar missing or changed; run fetch')
    classpath.append(str(client))
    natives = game_dir / 'natives'
    variables = {
        'natives_directory': str(natives), 'launcher_name': 'record-on-death-video', 'launcher_version': '0',
        'classpath': os.pathsep.join(classpath), 'auth_player_name': OFFLINE_NAME,
        'version_name': minecraft['version'], 'game_directory': str(game_dir),
        'assets_root': str(cache / 'assets'), 'assets_index_name': version['assetIndex']['id'],
        'auth_uuid': OFFLINE_UUID, 'auth_access_token': '0', 'clientid': '', 'auth_xuid': '',
        'version_type': 'release', 'resolution_width': str(width), 'resolution_height': str(height),
    }
    features = {'has_custom_resolution': True}
    for prop in properties:
        if not prop.startswith('-D') or '=' not in prop:
            raise FetchError(f'only -Dkey=value may follow --: {prop}')
    # The client runs in game_dir, so relative paths are made absolute against the caller's directory.
    properties = [absolute_path_property(p) for p in properties]
    jvm = ['-Xms1G', '-Xmx3G']
    jvm += arguments(version['arguments']['jvm'], os_name, variables, features)
    jvm += fabric['arguments'].get('jvm', [])
    game = arguments(version['arguments']['game'], os_name, variables, features)
    game += fabric['arguments'].get('game', [])
    return [str(java), *jvm, *properties, fabric['mainClass'], *game]


GAME_DIR_MARKER = '.record-on-death-video'


PATH_PROPERTIES = tuple(f'-Drecordondeath.video.{name}=' for name in ('input', 'output', 'skins'))


# The highest the settings screen offers ("Bright"): dark places stay darker than lit ones, but
# light level 0 is no longer black. The game rejects values above 1.0; brighter_lightmap lifts the
# dark end further.
GAMMA = '1.0'
LIGHTMAP = 'assets/minecraft/shaders/core/lightmap.fsh'
LIGHTMAP_END = '    fragColor = vec4(color, 1.0);\n'
# 0 and 1 stay where they are and the order of the light levels is kept.
LIGHTMAP_LIFT = '    color = pow(color, vec3(1.0 / 2.0));\n'


def absolute_path_property(prop):
    for prefix in PATH_PROPERTIES:
        if prop.startswith(prefix) and len(prop) > len(prefix):
            return prefix + str(Path(prop[len(prefix):]).absolute())
    return prop


def brighter_lightmap(client):
    """The client's own lightmap shader with one step added at the end, which brightens dark places.

    Made from the client jar at every start: the shader is Mojang's, so no copy of it is kept here.
    """
    with zipfile.ZipFile(client) as jar:
        try:
            shader = jar.read(LIGHTMAP).decode()
        except KeyError:
            raise FetchError(f'the client has no {LIGHTMAP}') from None
    if shader.count(LIGHTMAP_END) != 1:
        raise FetchError(f'{LIGHTMAP} has changed; adapt brighter_lightmap to this version of Minecraft')
    return shader.replace(LIGHTMAP_END, LIGHTMAP_LIFT + LIGHTMAP_END)


def prepare_game_dir(game_dir, cache, lock, mod):
    """Fresh mods/ with only the locked mods and ours, and options that skip first-run screens.

    Only a new empty directory or one this script made before (it holds GAME_DIR_MARKER) is used,
    so a real Minecraft folder given by mistake never loses its mods.
    """
    if game_dir.exists() and any(game_dir.iterdir()) and not (game_dir / GAME_DIR_MARKER).is_file():
        raise FetchError(f'game dir is not empty and was not made by this script: {game_dir}')
    lightmap = brighter_lightmap(cache / 'versions' / f"{lock['minecraft']['version']}.jar")
    for entry in lock['mods']:
        if not verified(cache / 'mods' / f"{entry['name']}.jar", entry['sha512']):
            raise FetchError(f"mod missing or changed: {entry['name']}; run fetch")
    game_dir.mkdir(parents=True, exist_ok=True)
    (game_dir / GAME_DIR_MARKER).touch()
    mods = game_dir / 'mods'
    if mods.is_symlink():
        raise FetchError(f'mods is a symlink: {mods}')
    if mods.exists():
        shutil.rmtree(mods)
    mods.mkdir()
    for entry in lock['mods']:
        shutil.copyfile(cache / 'mods' / f"{entry['name']}.jar", mods / f"{entry['name']}.jar")
    ours = mods / 'record-on-death-video.jar'
    shutil.copyfile(mod, ours)
    # The resources of a mod go before those of the game.
    with zipfile.ZipFile(ours, 'a') as jar:
        jar.writestr(LIGHTMAP, lightmap)
    options = game_dir / 'options.txt'
    if not options.exists():
        options.write_text(
            'onboardAccessibility:false\n'
            'skipMultiplayerWarning:true\n'
            'tutorialStep:none\n'
            'pauseOnLostFocus:false\n'
            'renderDistance:12\n'
            'simulationDistance:8\n'
            'narrator:0\n'
        )
    set_option(options, 'gamma', GAMMA)
    set_option(options, 'soundCategory_master', '1.0')
    set_option(options, 'soundCategory_music', '0.0')


def set_option(options, key, value):
    """Sets one line of options.txt and keeps the others, so a game dir made before still gets it."""
    lines = [line for line in options.read_text().splitlines() if not line.startswith(f'{key}:')]
    lines.append(f'{key}:{value}')
    options.write_text(''.join(f'{line}\n' for line in lines))


def default_os():
    return {'Darwin': 'osx', 'Linux': 'linux'}.get(platform.system(), 'unknown')


def main(argv=None):
    parser = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    sub = parser.add_subparsers(dest='action', required=True)
    p_fetch = sub.add_parser('fetch')
    p_fetch.add_argument('--cache', type=Path, required=True)
    p_fetch.add_argument('--os', choices=('linux', 'osx'), default=default_os())
    p_run = sub.add_parser('run')
    p_run.add_argument('--cache', type=Path, required=True)
    p_run.add_argument('--game-dir', type=Path, required=True)
    p_run.add_argument('--java', type=Path, required=True)
    p_run.add_argument('--mod', type=Path, required=True)
    p_run.add_argument('--os', choices=('linux', 'osx'), default=default_os())
    p_run.add_argument('--width', type=int, default=1280)
    p_run.add_argument('--height', type=int, default=720)
    p_run.add_argument('properties', nargs='*')
    args = parser.parse_args(argv)
    try:
        if args.action == 'fetch':
            fetch(args.cache.resolve(), args.os)
            return 0
        lock, _fabric = load_lock()
        game_dir = args.game_dir.resolve()
        cmd = command(args.cache.resolve(), game_dir, args.java, args.os, args.properties,
                      width=args.width, height=args.height)
        if not args.mod.is_file():
            warn(f'mod jar not found: {args.mod}')
            return 2
        prepare_game_dir(game_dir, args.cache.resolve(), lock, args.mod)
        return subprocess.run(cmd, cwd=game_dir).returncode
    except FetchError as e:
        warn(str(e))
        return 1
    except OSError as e:
        warn(str(e))
        return 2


if __name__ == '__main__':
    sys.exit(main())
