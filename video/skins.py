#!/usr/bin/env python3
"""Save the skins recorded in replays, for rendering them later without network access.

  skins.py --replays DIR --skins DIR [--budget SECONDS]

A Flashback replay carries, for every player it shows, the profile property "textures": base64 JSON with
the profile id, the skin URL and model, and the cape URL, as the server sent it when the replay was
recorded. This reads those from each replay (see replays.py for which), downloads the images from
textures.minecraft.net only (https, no redirects), checks them, and writes for <path>/<name>.zip

    <skins>/<path>/<name>/<uuid hex>.png, <uuid hex>-cape.png, skins.json

skins.json is written last and lists the players whose skin passed every check; it marks the replay as
done, so it is fetched once and a video rendered again later uses the skin of the recording. A player
whose skin cannot be used is left out with a warning and keeps the default skin in the video.
Exit codes: 0 all saved, 1 something was not saved, 2 usage error.
"""
import argparse
import base64
import binascii
import http.client
import json
import os
from pathlib import Path
import re
import struct
import sys
import tempfile
import time
import urllib.error
import urllib.request
import uuid as uuidlib
import zipfile
import zlib

# python3 -I leaves the script directory off sys.path.
sys.path.insert(0, str(Path(__file__).resolve().parent))
import replays  # noqa: E402

HOST = 'textures.minecraft.net'
PLAYER_NAME = re.compile(r'[A-Za-z0-9_]{1,16}')
# The texture id is the SHA-256 of the image in hex; a little slack for older ids.
TEXTURE_PATH = re.compile(r'/texture/([0-9a-f]{1,128})')
URL = re.compile(r'https?://textures\.minecraft\.net(/texture/[0-9a-f]{1,128})')
# Base64 of '{"' or '{\n': the start of the JSON object. A property value is a few hundred characters.
VALUE = re.compile(rb'(?:eyJ|ewo)[A-Za-z0-9+/]{40,4096}={0,2}')
IMAGE_LIMIT = 64 * 1024
# The chunks a skin may need; any other critical (upper-case) chunk is refused.
CRITICAL = {b'IHDR', b'PLTE', b'IDAT', b'IEND'}
SKIN_SIZES = {(64, 64), (64, 32)}
CAPE_SIZES = {(64, 32)}
REQUEST_TIMEOUT = 5
# For all replays and players together.
TIME_BUDGET = 300
PLAYER_LIMIT = 64
ENTRY_READ_LIMIT = 512 * 1024 ** 2
BLOCK = 1024 * 1024
OVERLAP = 8192
USER_AGENT = 'record-on-death-video'
MANIFEST = 'skins.json'


def warn(message):
    print(f'skins: warning: {message}', file=sys.stderr, flush=True)


def log(message):
    print(f'skins: {message}', flush=True)


def texture_id(url):
    """The texture id of a skin or cape URL, or None unless it is exactly a textures.minecraft.net texture."""
    if not isinstance(url, str):
        return None
    match = URL.fullmatch(url)
    return TEXTURE_PATH.fullmatch(match.group(1)).group(1) if match else None


def parse_value(raw):
    """The player of one textures property value: (uuid, skin id, model, cape id or None, name or None), or None."""
    try:
        data = json.loads(base64.b64decode(raw, validate=True))
    except (binascii.Error, ValueError, UnicodeError):
        return None
    if not isinstance(data, dict) or not isinstance(data.get('textures'), dict):
        return None
    try:
        player = uuidlib.UUID(hex=str(data.get('profileId')))
    except ValueError:
        return None
    if len(str(data.get('profileId'))) != 32:
        return None
    skin = data['textures'].get('SKIN')
    if not isinstance(skin, dict):
        return None
    skin_id = texture_id(skin.get('url'))
    if skin_id is None:
        return None
    metadata = skin.get('metadata')
    model = 'slim' if isinstance(metadata, dict) and metadata.get('model') == 'slim' else 'wide'
    cape = data['textures'].get('CAPE')
    cape_id = texture_id(cape.get('url')) if isinstance(cape, dict) else None
    name = data.get('profileName')
    if not isinstance(name, str) or not PLAYER_NAME.fullmatch(name):
        name = None
    return player, skin_id, model, cape_id, name


def players_in(zip_path):
    """Players recorded in a clip, by uuid, in the order first seen. Reads every entry of the zip as a stream."""
    found = {}
    with zipfile.ZipFile(zip_path) as archive:
        for entry in archive.infolist():
            if entry.is_dir():
                continue
            read = 0
            tail = b''
            with archive.open(entry) as f:
                while read < ENTRY_READ_LIMIT:
                    block = f.read(BLOCK)
                    if not block:
                        break
                    read += len(block)
                    data = tail + block
                    for match in VALUE.finditer(data):
                        parsed = parse_value(match.group())
                        if parsed and parsed[0] not in found and len(found) < PLAYER_LIMIT:
                            found[parsed[0]] = parsed
                    tail = data[-OVERLAP:]
    return list(found.values())


def check_png(data, sizes):
    """Raise ValueError unless data is a complete 8-bit RGB or RGBA PNG of one of the sizes."""
    if len(data) > IMAGE_LIMIT:
        raise ValueError('image too large')
    if data[:8] != b'\x89PNG\r\n\x1a\n':
        raise ValueError('not a PNG')
    pos, chunks, idat, ended = 8, [], [], False
    while pos < len(data):
        if pos + 12 > len(data):
            raise ValueError('truncated chunk')
        (length,) = struct.unpack('>I', data[pos:pos + 4])
        kind = data[pos + 4:pos + 8]
        body = data[pos + 8:pos + 8 + length]
        if len(body) != length or pos + 12 + length > len(data):
            raise ValueError('truncated chunk')
        (crc,) = struct.unpack('>I', data[pos + 8 + length:pos + 12 + length])
        if zlib.crc32(kind + body) != crc:
            raise ValueError('bad chunk CRC')
        if ended:
            raise ValueError('data after IEND')
        if kind[0:1].isupper() and kind not in CRITICAL:
            raise ValueError(f'unknown critical chunk {kind!r}')
        if kind == b'IDAT':
            if idat and chunks[-1] != b'IDAT':
                raise ValueError('IDAT chunks not consecutive')
            idat.append(body)
        chunks.append(kind)
        pos += 12 + length
        ended = kind == b'IEND'
    if (not ended or not idat or chunks[0] != b'IHDR' or data[8:12] != b'\x00\x00\x00\x0d'
            or chunks.count(b'IHDR') != 1 or chunks.count(b'IEND') != 1 or chunks.count(b'PLTE') > 1
            or data[-12:-8] != b'\x00\x00\x00\x00'):
        raise ValueError('bad chunk layout')
    width, height, depth, color, compression, filtering, interlace = struct.unpack('>IIBBBBB', data[16:29])
    if (width, height) not in sizes:
        raise ValueError(f'unexpected size {width}x{height}')
    if depth != 8 or color not in (2, 6) or compression or filtering or interlace:
        raise ValueError('unsupported PNG format')
    row = 1 + width * (4 if color == 6 else 3)
    expected = row * height
    inflater = zlib.decompressobj()
    try:
        pixels = inflater.decompress(b''.join(idat), expected + 1)
    except zlib.error as exc:
        raise ValueError(f'bad image data: {exc}') from None
    if len(pixels) != expected or not inflater.eof or inflater.unconsumed_tail or inflater.unused_data:
        raise ValueError('image data does not match the size')
    if any(pixels[i] > 4 for i in range(0, expected, row)):
        raise ValueError('bad row filter')


class NoRedirect(urllib.request.HTTPRedirectHandler):
    def redirect_request(self, req, fp, code, msg, headers, newurl):
        raise urllib.error.HTTPError(req.full_url, code, 'redirect refused', headers, fp)


def download(texture, timeout):
    """The image of a texture id from textures.minecraft.net over https, at most IMAGE_LIMIT + 1 bytes read.

    timeout bounds each socket wait and the whole read, but not a slow name lookup. Every failure is an OSError or a ValueError.
    """
    deadline = time.monotonic() + timeout
    opener = urllib.request.build_opener(NoRedirect)
    request = urllib.request.Request(f'https://{HOST}/texture/{texture}', headers={'User-Agent': USER_AGENT})
    try:
        with opener.open(request, timeout=timeout) as response:
            if response.status != 200:
                raise OSError(f'HTTP {response.status}')
            data = b''
            while len(data) <= IMAGE_LIMIT:
                if time.monotonic() > deadline:
                    raise OSError('download timed out')
                block = response.read(4096)
                if not block:
                    break
                data += block
    except http.client.HTTPException as exc:
        raise OSError(f'HTTP error: {exc!r}') from None
    if len(data) > IMAGE_LIMIT:
        raise ValueError('image too large')
    return data


def write_new(directory, name, data):
    fd, tmp = tempfile.mkstemp(prefix=f'.{name}.', suffix='.tmp', dir=directory)
    try:
        with os.fdopen(fd, 'wb') as f:
            f.write(data)
        os.chmod(tmp, 0o644)
        os.replace(tmp, directory / name)
    except BaseException:
        try:
            os.unlink(tmp)
        except FileNotFoundError:
            pass
        raise


def save_clip(zip_path, target, fetch, deadline):
    """Save the skins of one clip into target. Returns (saved, failed) counts of players."""
    players = players_in(zip_path)
    entries, failed = [], 0
    for player, skin_id, model, cape_id, player_name in players:
        name = player.hex
        try:
            remaining = deadline - time.monotonic()
            if remaining <= 0:
                raise OSError('time budget for skins used up')
            skin = fetch(skin_id, min(REQUEST_TIMEOUT, remaining))
            check_png(skin, SKIN_SIZES)
        except (OSError, ValueError) as exc:
            failed += 1
            warn(f'{zip_path.name}: skin of {player} not saved ({exc}); the default skin is used')
            continue
        write_new(target, f'{name}.png', skin)
        cape_name = None
        if cape_id is not None:
            try:
                remaining = deadline - time.monotonic()
                if remaining <= 0:
                    raise OSError('time budget for skins used up')
                cape = fetch(cape_id, min(REQUEST_TIMEOUT, remaining))
                check_png(cape, CAPE_SIZES)
                write_new(target, f'{name}-cape.png', cape)
                cape_name = f'{name}-cape.png'
            except (OSError, ValueError) as exc:
                warn(f'{zip_path.name}: cape of {player} not saved ({exc}); shown without a cape')
        entries.append({'uuid': str(player), 'name': player_name, 'skin': f'{name}.png', 'model': model, 'cape': cape_name})
    write_new(target, MANIFEST, (json.dumps({'players': entries}, indent=1) + '\n').encode())
    return len(entries), failed


def save(root, skins, clips, fetch=download, budget=TIME_BUDGET):
    """Save the skins of the replays (paths relative to root) under skins. Returns False on any warning."""
    ok = True
    deadline = time.monotonic() + budget
    for clip in clips:
        target = skins / clip.with_suffix('')
        try:
            if (target / MANIFEST).exists():
                continue
            if time.monotonic() >= deadline:
                raise OSError('time budget for skins used up')
            target.mkdir(parents=True, exist_ok=True)
            saved, failed = save_clip(root / clip, target, fetch, deadline)
            ok = ok and not failed
            log(f'{clip}: {saved} saved, {failed} failed')
        except (OSError, ValueError, zipfile.BadZipFile, RuntimeError, EOFError) as exc:
            ok = False
            warn(f'{clip}: skins not saved ({exc}); the video uses the default skins')
    return ok


def main(argv=None):
    parser = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    replays.add_arguments(parser)
    parser.add_argument('--skins', type=Path, required=True)
    parser.add_argument('--budget', type=float, default=TIME_BUDGET)
    args = parser.parse_args(argv)
    try:
        clips = replays.find(args.replays)
    except (OSError, ValueError) as exc:
        warn(str(exc))
        return 2
    return 0 if save(args.replays, args.skins, clips, budget=args.budget) else 1


if __name__ == '__main__':
    sys.exit(main())
