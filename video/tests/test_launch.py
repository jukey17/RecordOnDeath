import hashlib
import importlib.util
import io
import json
from pathlib import Path
import tempfile
import unittest
import zipfile
from unittest.mock import patch

SCRIPT = Path(__file__).resolve().parents[1] / 'launch.py'
spec = importlib.util.spec_from_file_location('launch', SCRIPT)
launch = importlib.util.module_from_spec(spec)
spec.loader.exec_module(launch)


def sha1(data):
    return hashlib.sha1(data).hexdigest()


class FakeResponse(io.BytesIO):
    def __init__(self, data, url):
        super().__init__(data)
        self.url = url

    def __enter__(self):
        return self

    def __exit__(self, *exc):
        return False


def lib(name, path, data=b'x', rules=None):
    entry = {'name': name, 'downloads': {'artifact': {
        'path': path, 'url': f'https://libraries.minecraft.net/{path}', 'sha1': sha1(data)}}}
    if rules is not None:
        entry['rules'] = rules
    return entry


LINUX_ONLY = [{'action': 'allow', 'os': {'name': 'linux'}}]
OSX_ONLY = [{'action': 'allow', 'os': {'name': 'osx'}}]


class RuleTest(unittest.TestCase):
    def test_no_rules_allows(self):
        self.assertTrue(launch.rule_allows(None, 'linux'))

    def test_os_name(self):
        self.assertTrue(launch.rule_allows(LINUX_ONLY, 'linux'))
        self.assertFalse(launch.rule_allows(LINUX_ONLY, 'osx'))

    def test_32_bit_and_old_windows_rules_never_match(self):
        self.assertFalse(launch.rule_allows([{'action': 'allow', 'os': {'arch': 'x86'}}], 'linux'))
        windows = [{'action': 'allow', 'os': {'name': 'windows', 'versionRange': {'max': '10.0.17134'}}}]
        self.assertFalse(launch.rule_allows(windows, 'windows'))

    def test_features(self):
        rules = [{'action': 'allow', 'features': {'has_custom_resolution': True}}]
        self.assertTrue(launch.rule_allows(rules, 'linux', {'has_custom_resolution': True}))
        self.assertFalse(launch.rule_allows(rules, 'linux', {}))

    def test_last_matching_rule_wins(self):
        rules = [{'action': 'allow'}, {'action': 'disallow', 'os': {'name': 'osx'}}]
        self.assertTrue(launch.rule_allows(rules, 'linux'))
        self.assertFalse(launch.rule_allows(rules, 'osx'))


class LibraryTest(unittest.TestCase):
    def test_maven_path(self):
        self.assertEqual(launch.maven_path('net.fabricmc:fabric-loader:0.20.1'),
                         'net/fabricmc/fabric-loader/0.20.1/fabric-loader-0.20.1.jar')
        self.assertEqual(launch.maven_path('org.lwjgl:lwjgl:3.4.3:natives-linux'),
                         'org/lwjgl/lwjgl/3.4.3/lwjgl-3.4.3-natives-linux.jar')
        with self.assertRaises(launch.FetchError):
            launch.maven_path('broken')

    def test_os_filter_and_fabric_override(self):
        version = {'libraries': [
            lib('org.ow2.asm:asm:9.6', 'org/ow2/asm/asm/9.6/asm-9.6.jar'),
            lib('org.lwjgl:lwjgl:3.4.3', 'org/lwjgl/lwjgl/3.4.3/lwjgl-3.4.3.jar'),
            lib('org.lwjgl:lwjgl:3.4.3:natives-linux', 'org/lwjgl/lwjgl/3.4.3/lwjgl-3.4.3-natives-linux.jar', rules=LINUX_ONLY),
            lib('org.lwjgl:lwjgl:3.4.3:natives-macos', 'org/lwjgl/lwjgl/3.4.3/lwjgl-3.4.3-natives-macos.jar', rules=OSX_ONLY),
        ]}
        fabric = {'libraries': [{'name': 'org.ow2.asm:asm:9.10.1', 'url': 'https://maven.fabricmc.net/', 'sha1': 'a' * 40}]}
        paths = [p for p, _u, _h in launch.libraries(version, fabric, 'linux')]
        self.assertEqual(paths, [
            'org/ow2/asm/asm/9.10.1/asm-9.10.1.jar',
            'org/lwjgl/lwjgl/3.4.3/lwjgl-3.4.3.jar',
            'org/lwjgl/lwjgl/3.4.3/lwjgl-3.4.3-natives-linux.jar',
        ])
        osx = [p for p, _u, _h in launch.libraries(version, fabric, 'osx')]
        self.assertIn('org/lwjgl/lwjgl/3.4.3/lwjgl-3.4.3-natives-macos.jar', osx)
        self.assertNotIn('org/lwjgl/lwjgl/3.4.3/lwjgl-3.4.3-natives-linux.jar', osx)

    def test_fabric_library_without_hash_fails(self):
        fabric = {'libraries': [{'name': 'net.fabricmc:fabric-loader:0.20.1', 'url': 'https://maven.fabricmc.net/'}]}
        with self.assertRaises(launch.FetchError):
            launch.libraries({'libraries': []}, fabric, 'linux')

    def test_prefers_sha256_from_fabric(self):
        fabric = {'libraries': [{'name': 'a:b:1', 'url': 'https://maven.fabricmc.net', 'sha1': 'a' * 40, 'sha256': 'b' * 64}]}
        [(path, url, expected)] = launch.libraries({'libraries': []}, fabric, 'linux')
        self.assertEqual(url, 'https://maven.fabricmc.net/a/b/1/b-1.jar')
        self.assertEqual(expected, 'b' * 64)


class DownloadTest(unittest.TestCase):
    def setUp(self):
        temp = tempfile.TemporaryDirectory()
        self.addCleanup(temp.cleanup)
        self.root = Path(temp.name)

    def test_host_allowlist(self):
        launch.check_url('https://cdn.modrinth.com/data/x.jar')
        for url in ('http://cdn.modrinth.com/x.jar', 'https://example.com/x.jar', 'https://cdn.modrinth.com.evil.test/x'):
            with self.assertRaises(launch.FetchError):
                launch.check_url(url)

    def test_download_verifies_hash(self):
        url = 'https://libraries.minecraft.net/a.jar'
        target = self.root / 'a.jar'
        with patch.object(launch, '_open', return_value=FakeResponse(b'good', url)):
            launch.download(url, target, sha1(b'good'))
        self.assertEqual(target.read_bytes(), b'good')

    def test_hash_mismatch_leaves_nothing(self):
        url = 'https://libraries.minecraft.net/a.jar'
        target = self.root / 'a.jar'
        with patch.object(launch, '_open', return_value=FakeResponse(b'evil', url)):
            with self.assertRaises(launch.FetchError):
                launch.download(url, target, sha1(b'good'))
        self.assertEqual(list(self.root.iterdir()), [])

    def test_redirect_to_other_host_fails(self):
        url = 'https://libraries.minecraft.net/a.jar'
        with patch.object(launch, '_open', return_value=FakeResponse(b'good', 'https://example.com/a.jar')):
            with self.assertRaises(launch.FetchError):
                launch.download(url, self.root / 'a.jar', sha1(b'good'))

    def test_redirect_is_checked_before_it_is_followed(self):
        handler = launch._AllowlistRedirect()
        request = launch.urllib.request.Request('https://cdn.modrinth.com/a.jar')
        with self.assertRaises(launch.FetchError):
            handler.redirect_request(request, None, 302, 'Found', {}, 'https://example.com/a.jar')
        followed = handler.redirect_request(request, None, 302, 'Found', {}, 'https://cdn.modrinth.com/b.jar')
        self.assertEqual(followed.full_url, 'https://cdn.modrinth.com/b.jar')

    def test_existing_verified_file_is_not_downloaded(self):
        target = self.root / 'a.jar'
        target.write_bytes(b'good')
        with patch.object(launch, '_open', side_effect=AssertionError('network used')):
            launch.download('https://libraries.minecraft.net/a.jar', target, sha1(b'good'))

    def test_unknown_hash_length(self):
        target = self.root / 'a.jar'
        target.write_bytes(b'x')
        with self.assertRaises(launch.FetchError):
            launch.verified(target, 'abc')


class CommandTest(unittest.TestCase):
    def setUp(self):
        temp = tempfile.TemporaryDirectory()
        self.addCleanup(temp.cleanup)
        self.root = Path(temp.name)
        self.cache = self.root / 'cache'
        client = b'client'
        library = b'library'
        version = {
            'libraries': [lib('org.lwjgl:lwjgl:3.4.3', 'org/lwjgl/lwjgl/3.4.3/lwjgl-3.4.3.jar', library)],
            'downloads': {'client': {'sha1': sha1(client)}},
            'assetIndex': {'id': '34'},
            'arguments': {
                'jvm': [{'rules': OSX_ONLY, 'value': ['-XstartOnFirstThread']},
                        '-Djava.library.path=${natives_directory}/java', '-cp', '${classpath}'],
                'game': ['--username', '${auth_player_name}', '--accessToken', '${auth_access_token}',
                         {'rules': [{'action': 'allow', 'features': {'is_demo_user': True}}], 'value': '--demo'},
                         {'rules': [{'action': 'allow', 'features': {'has_custom_resolution': True}}],
                          'value': ['--width', '${resolution_width}', '--height', '${resolution_height}']}],
            },
        }
        data = json.dumps(version).encode()
        (self.cache / 'versions').mkdir(parents=True)
        (self.cache / 'versions' / '26.4.1.json').write_bytes(data)
        (self.cache / 'versions' / '26.4.1.jar').write_bytes(client)
        jar = self.cache / 'libraries' / 'org/lwjgl/lwjgl/3.4.3/lwjgl-3.4.3.jar'
        jar.parent.mkdir(parents=True)
        jar.write_bytes(library)
        fabric = {'inheritsFrom': '26.4.1', 'mainClass': 'net.fabricmc.loader.impl.launch.knot.KnotClient',
                  'arguments': {'jvm': ['-DFabricMcEmu= net.minecraft.client.main.Main '], 'game': []}, 'libraries': []}
        (self.root / 'fabric.json').write_text(json.dumps(fabric))
        self.lock = self.root / 'fetch.json'
        self.lock.write_text(json.dumps({'minecraft': {'version': '26.4.1', 'url': 'https://piston-meta.mojang.com/v.json',
                                                       'sha1': sha1(data)}, 'fabric_profile': 'fabric.json', 'mods': []}))

    def build(self, os_name='linux', properties=()):
        return launch.command(self.cache, self.root / 'game', Path('/java'), os_name, list(properties),
                              lock_path=self.lock, width=640, height=360)

    def test_fetch_gets_the_sounds_but_not_the_music(self):
        names = ['minecraft/sounds.json', 'minecraft/sounds/mob/cow/hurt1.ogg', 'minecraft/sounds/music/menu/menu1.ogg', 'minecraft/lang/ja_jp.json']
        index = json.dumps({'objects': {name: {'hash': sha1(name.encode()), 'size': 1} for name in names}}).encode()
        version = json.loads((self.cache / 'versions' / '26.4.1.json').read_text())
        version['downloads']['client']['url'] = 'https://piston-data.mojang.com/client.jar'
        version['assetIndex'].update(url='https://piston-meta.mojang.com/34.json', sha1=sha1(index))
        data = json.dumps(version).encode()
        (self.cache / 'versions' / '26.4.1.json').write_bytes(data)
        lock = json.loads(self.lock.read_text())
        lock['minecraft']['sha1'] = sha1(data)
        self.lock.write_text(json.dumps(lock))
        (self.cache / 'assets/indexes').mkdir(parents=True)
        (self.cache / 'assets/indexes/34.json').write_bytes(index)
        fetched = []

        def response(request):
            fetched.append(request.full_url.rsplit('/', 1)[1])
            name = next(name for name in names if sha1(name.encode()) == fetched[-1])
            return FakeResponse(name.encode(), request.full_url)
        with patch.object(launch, '_open', side_effect=response):
            launch.fetch(self.cache, 'linux', self.lock)
        self.assertEqual(sorted(fetched), sorted(sha1(name.encode()) for name in names if '/music/' not in name))

    def test_offline_linux_command(self):
        cmd = self.build(properties=['-Drecordondeath.video.input=/in/replay.zip'])
        self.assertEqual(cmd[0], '/java')
        self.assertNotIn('-XstartOnFirstThread', cmd)
        self.assertNotIn('--demo', cmd)
        main = cmd.index('net.fabricmc.loader.impl.launch.knot.KnotClient')
        self.assertIn('-Drecordondeath.video.input=/in/replay.zip', cmd[:main])
        self.assertEqual(cmd[main + 1:], ['--username', launch.OFFLINE_NAME, '--accessToken', '0',
                                          '--width', '640', '--height', '360'])
        classpath = cmd[cmd.index('-cp') + 1]
        self.assertTrue(classpath.endswith('26.4.1.jar'))
        self.assertIn('lwjgl-3.4.3.jar', classpath)

    def test_osx_starts_on_first_thread(self):
        self.assertIn('-XstartOnFirstThread', self.build('osx'))

    def test_only_system_properties_after_separator(self):
        with self.assertRaises(launch.FetchError):
            self.build(properties=['-javaagent:/x.jar'])

    def test_changed_library_is_refused(self):
        (self.cache / 'libraries' / 'org/lwjgl/lwjgl/3.4.3/lwjgl-3.4.3.jar').write_bytes(b'tampered')
        with self.assertRaises(launch.FetchError):
            self.build()

    def test_unknown_placeholder_fails(self):
        with self.assertRaises(launch.FetchError):
            launch.substitute('${nope}', {})

    def test_fabric_profile_for_other_version_fails(self):
        (self.root / 'fabric.json').write_text(json.dumps({'inheritsFrom': '26.5'}))
        with self.assertRaises(launch.FetchError):
            launch.load_lock(self.lock)


class GameDirTest(unittest.TestCase):
    def setUp(self):
        temp = tempfile.TemporaryDirectory()
        self.addCleanup(temp.cleanup)
        self.root = Path(temp.name)
        self.cache = self.root / 'cache'
        (self.cache / 'mods').mkdir(parents=True)
        self.jar = b'flashback'
        (self.cache / 'mods' / 'flashback.jar').write_bytes(self.jar)
        self.client = self.cache / 'versions/26.4.1.jar'
        self.client.parent.mkdir()
        self.shader('void main() {\n    fragColor = vec4(color, 1.0);\n}\n')
        self.lock = {'minecraft': {'version': '26.4.1'}, 'mods': [{'name': 'flashback', 'sha512': hashlib.sha512(self.jar).hexdigest()}]}
        self.mod = self.root / 'ours.jar'
        with zipfile.ZipFile(self.mod, 'w') as jar:
            jar.writestr('fabric.mod.json', '{}')

    def shader(self, text):
        with zipfile.ZipFile(self.client, 'w') as jar:
            jar.writestr(launch.LIGHTMAP, text)

    def test_the_lightmap_of_the_client_is_brightened(self):
        launch.prepare_game_dir(self.root / 'game', self.cache, self.lock, self.mod)
        with zipfile.ZipFile(self.root / 'game/mods/record-on-death-video.jar') as jar:
            self.assertEqual(jar.read(launch.LIGHTMAP).decode(),
                             'void main() {\n    color = pow(color, vec3(1.0 / 2.0));\n    fragColor = vec4(color, 1.0);\n}\n')
            self.assertIn('fabric.mod.json', jar.namelist())
        with zipfile.ZipFile(self.mod) as jar:
            self.assertEqual(jar.namelist(), ['fabric.mod.json'])

    def test_a_changed_lightmap_is_refused(self):
        self.shader('void main() {}\n')
        with self.assertRaises(launch.FetchError):
            launch.prepare_game_dir(self.root / 'game', self.cache, self.lock, self.mod)

    def test_new_directory_is_prepared_and_reused(self):
        game = self.root / 'game'
        launch.prepare_game_dir(game, self.cache, self.lock, self.mod)
        self.assertEqual(sorted(p.name for p in (game / 'mods').iterdir()), ['flashback.jar', 'record-on-death-video.jar'])
        options = (game / 'options.txt').read_text().splitlines()
        self.assertIn('onboardAccessibility:false', options)
        self.assertIn('gamma:1.0', options)
        self.assertIn('soundCategory_master:1.0', options)
        self.assertIn('soundCategory_music:0.0', options)
        launch.prepare_game_dir(game, self.cache, self.lock, self.mod)

    def test_game_dir_made_before_gets_the_gamma(self):
        game = self.root / 'game'
        game.mkdir()
        (game / launch.GAME_DIR_MARKER).touch()
        (game / 'options.txt').write_text('gamma:0.5\nrenderDistance:6\n')
        launch.prepare_game_dir(game, self.cache, self.lock, self.mod)
        options = (game / 'options.txt').read_text().splitlines()
        self.assertEqual([line for line in options if line.startswith('gamma:')], ['gamma:1.0'])
        self.assertIn('renderDistance:6', options)

    def test_game_dir_made_before_gets_the_sound(self):
        game = self.root / 'game'
        game.mkdir()
        (game / launch.GAME_DIR_MARKER).touch()
        (game / 'options.txt').write_text('soundCategory_master:0.0\n')
        launch.prepare_game_dir(game, self.cache, self.lock, self.mod)
        options = (game / 'options.txt').read_text().splitlines()
        self.assertEqual([line for line in options if line.startswith('soundCategory_master:')], ['soundCategory_master:1.0'])

    def test_foreign_directory_keeps_its_mods(self):
        game = self.root / 'minecraft'
        (game / 'mods').mkdir(parents=True)
        (game / 'mods' / 'precious.jar').write_bytes(b'x')
        with self.assertRaises(launch.FetchError):
            launch.prepare_game_dir(game, self.cache, self.lock, self.mod)
        self.assertTrue((game / 'mods' / 'precious.jar').is_file())

    def test_changed_mod_is_refused(self):
        (self.cache / 'mods' / 'flashback.jar').write_bytes(b'tampered')
        with self.assertRaises(launch.FetchError):
            launch.prepare_game_dir(self.root / 'game', self.cache, self.lock, self.mod)
        self.assertFalse((self.root / 'game').exists())

    def test_relative_paths_are_made_absolute(self):
        made = launch.absolute_path_property('-Drecordondeath.video.input=clip.zip')
        self.assertEqual(made, '-Drecordondeath.video.input=' + str(Path('clip.zip').absolute()))
        self.assertEqual(launch.absolute_path_property('-Drecordondeath.video.camera=first'),
                         '-Drecordondeath.video.camera=first')
        self.assertEqual(launch.absolute_path_property('-Drecordondeath.video.output=/out/a.mp4'),
                         '-Drecordondeath.video.output=/out/a.mp4')


class RepositoryLockTest(unittest.TestCase):
    def test_lock_uses_allowed_hosts_and_full_hashes(self):
        lock, fabric = launch.load_lock()
        launch.check_url(lock['minecraft']['url'])
        self.assertEqual(len(lock['minecraft']['sha1']), 40)
        for mod in lock['mods']:
            launch.check_url(mod['url'])
            self.assertEqual(len(mod['sha512']), 128)
        for entry in fabric['libraries']:
            launch.check_url(entry['url'])
            self.assertTrue(entry.get('sha256') or entry.get('sha1'), entry['name'])


if __name__ == '__main__':
    unittest.main()
