import base64
import email.message
import http.client
import io
import json
from pathlib import Path
import struct
import sys
import tempfile
import unittest
import urllib.request
import urllib.response
import uuid
import zipfile
import zlib
from unittest.mock import patch

sys.path.insert(0, str(Path(__file__).resolve().parents[1]))
import skins  # noqa: E402

STEVE = uuid.UUID('00112233-4455-6677-8899-aabbccddeeff')
ALEX = uuid.UUID('0f1e2d3c-4b5a-6978-8796-a5b4c3d2e1f0')
SKIN_ID = '0123456789abcdef' * 4
CAPE_ID = 'ab' * 32
ALEX_ID = 'cd' * 32


def chunk(kind, body):
    return struct.pack('>I', len(body)) + kind + body + struct.pack('>I', zlib.crc32(kind + body))


def png(width, height, color_type=6, rows=None, extra=b'', iend=b'', split=False, tail=b''):
    pixel = 4 if color_type == 6 else 3
    raw = rows if rows is not None else b''.join(b'\x00' + b'\x10' * (width * pixel) for _ in range(height))
    ihdr = chunk(b'IHDR', struct.pack('>IIBBBBB', width, height, 8, color_type, 0, 0, 0))
    data = zlib.compress(raw) + tail
    idat = chunk(b'IDAT', data[:10]) + extra + chunk(b'IDAT', data[10:]) if split else chunk(b'IDAT', data)
    return b'\x89PNG\r\n\x1a\n' + ihdr + (b'' if split else extra) + idat + chunk(b'IEND', iend)


def textures(player, skin, model=None, cape=None, scheme='http', host='textures.minecraft.net', name='x'):
    data = {'timestamp': 1767225600000, 'profileId': player.hex, 'profileName': name, 'signatureRequired': True,
            'textures': {'SKIN': {'url': f'{scheme}://{host}/texture/{skin}'}}}
    if model:
        data['textures']['SKIN']['metadata'] = {'model': model}
    if cape:
        data['textures']['CAPE'] = {'url': f'http://textures.minecraft.net/texture/{cape}'}
    return base64.b64encode(json.dumps(data, indent=2).encode())


class SkinsTest(unittest.TestCase):
    def setUp(self):
        temp = tempfile.TemporaryDirectory()
        self.addCleanup(temp.cleanup)
        self.root = Path(temp.name)
        self.run_dir = self.root / 'replays/Steve'
        self.run_dir.mkdir(parents=True)
        self.skins = self.root / 'skins'
        self.skins.mkdir()
        self.images = {SKIN_ID: png(64, 64), CAPE_ID: png(64, 32), ALEX_ID: png(64, 32)}
        self.fetched = []

    def fetch(self, texture, timeout):
        self.fetched.append(texture)
        if texture not in self.images:
            raise OSError('HTTP 404')
        return self.images[texture]

    def clip(self, name, *values, entry='c0.flashback'):
        # Property values sit between binary packet bytes, as in a Flashback chunk.
        stream = b'\x00\x83\x07'.join([b'\xff\x10'] + list(values) + [b'\x01\x80\x02sig'])
        path = self.run_dir / name
        with zipfile.ZipFile(path, 'w') as z:
            z.writestr('metadata.json', '{"name":"x"}')
            z.writestr(entry, stream)
        return path

    def save(self, **options):
        root = self.root / 'replays'
        return skins.save(root, self.skins, skins.replays.find(root), **{'fetch': self.fetch, **options})

    def manifest(self, stem):
        return json.loads((self.skins / 'Steve' / stem / 'skins.json').read_text())

    def test_texture_id_accepts_only_the_texture_host(self):
        self.assertEqual(skins.texture_id(f'http://textures.minecraft.net/texture/{SKIN_ID}'), SKIN_ID)
        self.assertEqual(skins.texture_id(f'https://textures.minecraft.net/texture/{SKIN_ID}'), SKIN_ID)
        for url in (f'http://textures.minecraft.net.evil.example/texture/{SKIN_ID}',
                    f'http://evil.example/texture/{SKIN_ID}',
                    f'http://user@textures.minecraft.net/texture/{SKIN_ID}',
                    f'http://textures.minecraft.net:8080/texture/{SKIN_ID}',
                    f'http://textures.minecraft.net/texture/{SKIN_ID}?x=1',
                    f'http://textures.minecraft.net/texture/{SKIN_ID}#x',
                    'http://textures.minecraft.net/texture/../x',
                    f'http://textures.minecraft.net/texture/{SKIN_ID.upper()}',
                    f'ftp://textures.minecraft.net/texture/{SKIN_ID}',
                    f'file://textures.minecraft.net/texture/{SKIN_ID}', None, 3):
            with self.subTest(url=url):
                self.assertIsNone(skins.texture_id(url))

    def test_check_png(self):
        skins.check_png(png(64, 64), skins.SKIN_SIZES)
        skins.check_png(png(64, 32, color_type=2), skins.SKIN_SIZES)
        good = png(64, 64)
        bad_crc = good[:40] + bytes([good[40] ^ 1]) + good[41:]
        cases = {
            'size': ('unexpected size', png(32, 32)),
            'larger skin': ('unexpected size', png(128, 64)),
            'not png': ('not a PNG', b'GIF89a' + good[6:]),
            'crc': ('bad chunk CRC', bad_crc),
            'truncated': ('truncated chunk', good[:-5]),
            'trailing': ('truncated chunk', good + b'x'),
            'chunk after IEND': ('data after IEND', good + chunk(b'tEXt', b'a\x00b')),
            'too large': ('image too large', good[:-12] + b'\x00' * skins.IMAGE_LIMIT),
            'short data': ('does not match the size', png(64, 64, rows=b'\x00' * 10)),
            'long data': ('does not match the size', png(64, 64, rows=b'\x00' * (257 * 64 + 1))),
            'bad filter': ('bad row filter', png(64, 64, rows=b''.join(b'\x09' + b'\x00' * 256 for _ in range(64)))),
            'palette': ('unsupported PNG format', png(64, 64, color_type=3, rows=b''.join(b'\x00' + b'\x00' * 64 for _ in range(64)))),
            'second IHDR': ('bad chunk layout', png(64, 64, extra=chunk(b'IHDR', struct.pack('>IIBBBBB', 64, 32, 8, 6, 0, 0, 0)))),
            'unknown critical chunk': ('unknown critical chunk', png(64, 64, extra=chunk(b'XYZW', b'1'))),
            'IEND with data': ('bad chunk layout', png(64, 64, iend=b'x')),
            'split IDAT': ('not consecutive', png(64, 64, split=True, extra=chunk(b'tEXt', b'a\x00b'))),
            'data after the stream': ('does not match the size', png(64, 64, tail=b'junk')),
        }
        for label, (message, data) in cases.items():
            with self.subTest(label), self.assertRaisesRegex(ValueError, message):
                skins.check_png(data, skins.SKIN_SIZES)
        with self.assertRaisesRegex(ValueError, 'unexpected size'):
            skins.check_png(png(64, 64), skins.CAPE_SIZES)
        # Ancillary chunks and IDAT split over consecutive chunks are fine.
        skins.check_png(png(64, 64, extra=chunk(b'tEXt', b'a\x00b')), skins.SKIN_SIZES)
        skins.check_png(png(64, 64, split=True), skins.SKIN_SIZES)

    def test_saves_every_player_with_model_and_cape(self):
        self.clip('2026-01-02_03-04-05-006.zip', textures(STEVE, SKIN_ID, 'slim', CAPE_ID),
                  textures(ALEX, ALEX_ID), textures(STEVE, SKIN_ID, 'slim', CAPE_ID))
        self.assertTrue(self.save())
        target = self.skins / 'Steve/2026-01-02_03-04-05-006'
        self.assertEqual(self.manifest(target.name), {'players': [
            {'uuid': str(STEVE), 'name': 'x', 'skin': f'{STEVE.hex}.png', 'model': 'slim', 'cape': f'{STEVE.hex}-cape.png'},
            {'uuid': str(ALEX), 'name': 'x', 'skin': f'{ALEX.hex}.png', 'model': 'wide', 'cape': None}]})
        self.assertEqual((target / f'{STEVE.hex}.png').read_bytes(), self.images[SKIN_ID])
        self.assertEqual((target / f'{STEVE.hex}-cape.png').read_bytes(), self.images[CAPE_ID])
        self.assertEqual((target / f'{ALEX.hex}.png').stat().st_mode & 0o777, 0o644)
        self.assertEqual(sorted(self.fetched), sorted([SKIN_ID, CAPE_ID, ALEX_ID]))
        # Done clips are not fetched again, so a video rendered later keeps the skin of the recording.
        self.fetched.clear()
        self.images[SKIN_ID] = png(64, 32)
        self.assertTrue(self.save())
        self.assertEqual(self.fetched, [])
        self.assertEqual((target / f'{STEVE.hex}.png').read_bytes(), png(64, 64))

    def test_player_names(self):
        self.clip('a.zip', textures(STEVE, SKIN_ID, name='Steve_1'), textures(ALEX, ALEX_ID, name='../Alex'))
        self.assertTrue(self.save())
        self.assertEqual([p['name'] for p in self.manifest('a')['players']], ['Steve_1', None])

    def test_a_failed_player_keeps_the_default_skin(self):
        self.images[SKIN_ID] = png(16, 16)
        self.images[CAPE_ID] = b'not a png'
        self.clip('a.zip', textures(STEVE, SKIN_ID), textures(ALEX, ALEX_ID, cape=CAPE_ID))
        with patch('sys.stderr') as stderr:
            self.assertFalse(self.save())
        warnings = ''.join(call.args[0] for call in stderr.write.call_args_list)
        self.assertIn(f'skin of {STEVE} not saved', warnings)
        self.assertIn(f'cape of {ALEX} not saved', warnings)
        self.assertEqual(self.manifest('a'), {'players': [
            {'uuid': str(ALEX), 'name': 'x', 'skin': f'{ALEX.hex}.png', 'model': 'wide', 'cape': None}]})
        self.assertFalse((self.skins / 'Steve/a' / f'{STEVE.hex}.png').exists())

    def test_ignores_other_hosts_and_junk(self):
        self.clip('a.zip', textures(STEVE, SKIN_ID, host='evil.example'), b'eyJub3QganNvbiBhdCBhbGwgYnV0IGxvbmcgZW5vdWdoIHRvIG1hdGNo',
                  base64.b64encode(b'{"textures": {"SKIN": {"url": "http://textures.minecraft.net/texture/ab"}}, "profileId": "x"}'))
        self.assertTrue(self.save())
        self.assertEqual(self.manifest('a'), {'players': []})
        self.assertEqual(self.fetched, [])

    def test_finds_values_across_read_blocks(self):
        with patch.object(skins, 'BLOCK', 64):
            self.clip('a.zip', b'\x00' * 50 + textures(STEVE, SKIN_ID))
            self.assertEqual([p[0] for p in skins.players_in(self.run_dir / 'a.zip')], [STEVE])

    def test_time_budget(self):
        self.clip('b.zip', textures(STEVE, SKIN_ID))
        with patch('sys.stderr') as stderr:
            self.assertFalse(self.save(budget=0))
        self.assertIn('time budget', ''.join(call.args[0] for call in stderr.write.call_args_list))
        self.assertEqual(self.fetched, [])
        # Not marked as done, so the next run fetches them.
        self.assertTrue(self.save())
        self.assertEqual(len(self.manifest('b')['players']), 1)

    def download(self, *responses):
        """What skins.download returns when the host answers with the (status, headers, body), and the URLs it asked for."""
        requested = []
        answers = iter(responses)

        class Host(urllib.request.HTTPHandler, urllib.request.HTTPSHandler):
            def https_open(self, request):
                requested.append(request.full_url)
                status, headers, body = next(answers)
                message = email.message.Message()
                for name, value in headers.items():
                    message[name] = value
                response = urllib.response.addinfourl(body, message, request.full_url, status)
                response.msg = 'x'
                return response

            # Nothing reaches the network, also when the URL is wrong.
            http_open = https_open

        build_opener = urllib.request.build_opener
        with patch('urllib.request.build_opener', lambda *handlers: build_opener(*handlers, Host)):
            try:
                return skins.download(SKIN_ID, 5), requested
            except (OSError, ValueError) as exc:
                return exc, requested

    def test_download(self):
        url = f'https://textures.minecraft.net/texture/{SKIN_ID}'
        self.assertEqual(self.download((200, {}, io.BytesIO(b'image'))), (b'image', [url]))

    def test_download_follows_no_redirect(self):
        for location in ('https://evil.example/x', f'https://textures.minecraft.net/texture/{ALEX_ID}'):
            with self.subTest(location):
                error, requested = self.download((302, {'Location': location}, io.BytesIO()), (200, {}, io.BytesIO(b'image')))
                self.assertIsInstance(error, OSError)
                self.assertIn('redirect refused', str(error))
                self.assertEqual(len(requested), 1)

    def test_download_errors(self):
        class Interrupted(io.BytesIO):
            def read(self, *args):
                raise http.client.IncompleteRead(b'part')

        for message, status, body in (('404', 404, io.BytesIO()), ('HTTP 204', 204, io.BytesIO()), ('IncompleteRead', 200, Interrupted())):
            with self.subTest(message):
                error, _ = self.download((status, {}, body))
                self.assertIsInstance(error, OSError)
                self.assertIn(message, str(error))

    def test_download_refuses_more_than_the_limit(self):
        read = []

        class Large(io.BytesIO):
            def read(self, *args):
                read.append(super().read(*args))
                return read[-1]

        error, _ = self.download((200, {}, Large(b'x' * (4 * skins.IMAGE_LIMIT))))
        self.assertIsInstance(error, ValueError)
        self.assertIn('image too large', str(error))
        self.assertLess(sum(map(len, read)), 2 * skins.IMAGE_LIMIT)
        self.assertEqual(len(self.download((200, {}, io.BytesIO(b'x' * skins.IMAGE_LIMIT)))[0]), skins.IMAGE_LIMIT)

    def test_a_broken_replay_does_not_stop_the_others(self):
        (self.run_dir / 'broken.zip').write_bytes(b'not a zip')
        self.clip('ok.zip', textures(STEVE, SKIN_ID))
        with patch('sys.stderr'):
            self.assertFalse(self.save())
        self.assertTrue((self.skins / 'Steve/ok/skins.json').exists())

    def test_command_line(self):
        self.clip('a.zip', b'nothing')
        replays = self.root / 'replays'
        with patch('sys.stdout'), patch('sys.stderr'):
            self.assertEqual(skins.main(['--replays', str(replays), '--skins', str(self.skins)]), 0)
            self.assertEqual(skins.main(['--replays', str(replays / 'missing'), '--skins', str(self.skins)]), 2)
        self.assertEqual(self.manifest('a'), {'players': []})


if __name__ == '__main__':
    unittest.main()
