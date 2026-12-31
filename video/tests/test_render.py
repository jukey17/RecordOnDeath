import json
import os
from pathlib import Path
import subprocess
import sys
import tempfile
import time
import unittest
import zipfile

SCRIPT = Path(__file__).resolve().parents[1] / 'render.py'
sys.path.insert(0, str(SCRIPT.parent))
import render  # noqa: E402

# Writes the output unless the name has "bad" in it (exit 3, as for a replay that does not open).
LAUNCH = '''#!/usr/bin/env python3
import sys
from pathlib import Path
replay, output = sys.argv[1], sys.argv[2]
with open(sys.argv[0] + '.log', 'a') as log:
    log.write(Path(replay).name + ' ' + ' '.join(sys.argv[3:]) + '\\n')
if 'bad' in Path(replay).name:
    sys.exit(3)
Path(output).write_bytes(b'raw:' + Path(replay).read_bytes())
'''

# Copies for +faststart (with the voice, if there is a second input), reports a duration for "-i <file>" alone, writes a frame for -frames:v.
FFMPEG = '''#!/usr/bin/env python3
import os, sys
from pathlib import Path
args = sys.argv[1:]
with open(sys.argv[0] + '.log', 'a') as log:
    log.write(' '.join(args) + '\\n')
if '-movflags' in args:
    if os.environ.get('FASTSTART_HANG') == '1':
        import time
        time.sleep(30)
    voice = args.count('-i') > 1
    if voice and os.environ.get('VOICE_HANG') == '1':
        import time
        time.sleep(30)
    Path(args[-1]).write_bytes(b'voice' if voice else b'web:' + Path(args[args.index('-i') + 1]).read_bytes())
    if voice and os.environ.get('VOICE_FAIL') == '1':
        sys.exit(1)
elif '-frames:v' in args:
    if os.environ.get('THUMB_FAIL') == '1':
        sys.exit(1)
    Path(args[-1]).write_bytes(b'jpeg')
else:
    if 'ogg' in args and os.environ.get('PROBE_HANG') == '1':
        import time
        time.sleep(30)
    seconds = os.environ.get('VOICE_LENGTH', '60.00') if 'ogg' in args else '60.03'
    print('  Duration: 00:00:' + seconds + ', start: 0.000000, bitrate: 5566 kb/s', file=sys.stderr)
    sys.exit(1)
'''


class RenderCase(unittest.TestCase):
    def setUp(self):
        temp = tempfile.TemporaryDirectory()
        self.addCleanup(temp.cleanup)
        self.root = Path(temp.name)
        self.replays, self.videos, self.skins = (self.root / name for name in ('replays', 'videos', 'skins'))
        for directory in (self.replays, self.videos, self.skins, self.root / 'tmp'):
            directory.mkdir()
        self.launch = self.write_tool('launch', LAUNCH)
        self.ffmpeg = self.write_tool('ffmpeg', FFMPEG)

    def write_tool(self, name, body):
        path = self.root / name
        path.write_text(body.replace('#!/usr/bin/env python3', '#!' + sys.executable, 1))
        path.chmod(0o755)
        return path

    def clip(self, name, content=b'zip', time=1000):
        path = self.replays / name
        path.parent.mkdir(exist_ok=True)
        path.write_bytes(content)
        os.utime(path, (time, time))

    def run_script(self, *options, videos=None, **env):
        env = {**os.environ, 'RENDER_LAUNCH': str(self.launch), 'RENDER_FFMPEG': str(self.ffmpeg), 'TMPDIR': str(self.root / 'tmp'), **env}
        return subprocess.run([sys.executable, '-I', str(SCRIPT), '--replays', str(self.replays), '--videos', str(videos or self.videos),
                               '--skins', str(self.skins), *options], env=env, capture_output=True, text=True)

    def launched(self):
        log = Path(str(self.launch) + '.log')
        return [line.split()[0] for line in log.read_text().splitlines()] if log.exists() else []


class RenderTest(RenderCase):
    def test_renders_the_newest_first_and_only_once(self):
        self.clip('Steve/old.zip', b'old', 1000)
        self.clip('Alex/new.zip', b'new', 2000)
        result = self.run_script()
        self.assertEqual(result.returncode, 0, result.stderr)
        self.assertEqual(self.launched(), ['new.zip', 'old.zip'])
        self.assertEqual((self.videos / 'Steve/old.mp4').read_bytes(), b'web:raw:old')
        self.assertEqual((self.videos / 'Steve/old.jpg').read_bytes(), b'jpeg')
        self.assertEqual((self.videos / 'Steve/old.mp4').stat().st_mode & 0o777, 0o644)
        self.assertEqual(sorted(p.name for p in (self.videos / 'Steve').iterdir()), ['old.jpg', 'old.mp4'])
        self.assertEqual(list((self.root / 'tmp').iterdir()), [])
        # Five seconds before the end of a 60.03 s video.
        self.assertIn('-ss 55.03 ', Path(str(self.ffmpeg) + '.log').read_text())
        self.assertEqual(self.run_script().returncode, 0)
        self.assertEqual(len(self.launched()), 2)

    def test_videos_next_to_the_replays(self):
        self.clip('Steve/a.zip')
        self.assertEqual(self.run_script(videos=self.replays).returncode, 0)
        self.assertEqual(sorted(p.name for p in (self.replays / 'Steve').iterdir()), ['a.jpg', 'a.mp4', 'a.zip'])

    def test_passes_the_options_and_the_skins(self):
        self.clip('Steve/a.zip')
        (self.skins / 'Steve/a').mkdir(parents=True)
        self.assertEqual(self.run_script('--camera', 'first', '--back', '6', '--fps', '60', '--width', '1920', '--height', '1080').returncode, 0)
        log = Path(str(self.launch) + '.log').read_text()
        for name, value in {'camera': 'first', 'back': '6.0', 'fps': '60', 'width': '1920', 'height': '1080', 'timeout': '840',
                            'skins': self.skins / 'Steve/a'}.items():
            self.assertIn(f' -Drecordondeath.video.{name}={value}', log)
        self.assertNotIn('video.pitch', log)

    def test_a_failure_is_marked_and_tried_again_only_on_request(self):
        self.clip('Steve/bad.zip')
        self.clip('Steve/good.zip')
        result = self.run_script()
        self.assertEqual(result.returncode, 1)
        self.assertIn('failed to render Steve/bad.zip (exit 3)', result.stderr)
        self.assertEqual((self.videos / 'Steve/bad.failed').read_text(), 'exit=3\n')
        self.assertTrue((self.videos / 'Steve/good.mp4').exists())
        self.assertEqual(self.run_script().returncode, 0)
        self.assertEqual(self.launched().count('bad.zip'), 1)
        self.launch.write_text(self.launch.read_text().replace("'bad' in", "'worse' in"))
        self.assertEqual(self.run_script('--retry').returncode, 0)
        self.assertTrue((self.videos / 'Steve/bad.mp4').exists())
        self.assertFalse((self.videos / 'Steve/bad.failed').exists())

    def test_video_without_thumbnail(self):
        self.clip('Steve/a.zip')
        result = self.run_script(THUMB_FAIL='1')
        self.assertEqual(result.returncode, 0, result.stderr)
        self.assertIn('thumbnail failed', result.stderr)
        self.assertEqual([p.name for p in (self.videos / 'Steve').iterdir()], ['a.mp4'])

    def test_a_replay_saved_meanwhile_is_rendered(self):
        self.clip('Steve/a.zip')
        self.launch.write_text(self.launch.read_text() + f"\n(Path({str(self.replays)!r}) / 'Steve/b.zip').write_bytes(b'zip')\n")
        self.assertEqual(self.run_script().returncode, 0)
        self.assertEqual(self.launched(), ['a.zip', 'b.zip'])

    def test_the_limit_covers_ffmpeg(self):
        self.clip('Steve/a.zip')
        start = time.monotonic()
        self.assertEqual(self.run_script('--timeout', '3', FASTSTART_HANG='1').returncode, 1)
        self.assertLess(time.monotonic() - start, 20)
        self.assertEqual((self.videos / 'Steve/a.failed').read_text(), 'exit=124\n')

    def test_a_hung_command_and_its_children_are_killed(self):
        marker = self.root / 'child-survived'
        self.assertEqual(render.run_group(['sh', '-c', f'(sleep 3; touch {marker}) & sleep 30'], 1), 124)
        time.sleep(3.5)
        self.assertFalse(marker.exists())

    def test_the_window_is_small_and_the_video_is_not(self):
        args = render.parse(['--replays', str(self.replays), '--videos', str(self.videos), '--width', '1920', '--height', '1080'])
        command = render.launch_command(Path('a.zip'), Path('a.mp4'), Path('game'), 840, None, args)
        separator = command.index('--')
        self.assertEqual(command[command.index('--width') + 1], str(render.WINDOW[0]))
        self.assertEqual(command[command.index('--height') + 1], str(render.WINDOW[1]))
        self.assertIn('-Drecordondeath.video.width=1920', command[separator:])
        self.assertIn('-Drecordondeath.video.height=1080', command[separator:])

    def test_logs_the_times(self):
        self.clip('Steve/a.zip')
        self.assertRegex(self.run_script().stdout, r'times: client \d+\.\d s ffmpeg \d+\.\d s')

    def test_a_client_without_enough_memory(self):
        self.clip('Steve/a.zip')
        self.launch.write_text(self.launch.read_text() + '\nimport os, signal\nos.kill(os.getpid(), signal.SIGKILL)\n')
        result = self.run_script()
        self.assertEqual(result.returncode, 1)
        self.assertIn('RENDER_MEMORY', result.stderr)
        self.assertEqual((self.videos / 'Steve/a.failed').read_text(), 'exit=137\n')

    def test_usage_errors(self):
        for options in (['--timeout', '0'], ['--camera', 'side'], ['--voice-volume', '-1'], ['--game-volume', 'nan']):
            self.assertEqual(self.run_script(*options).returncode, 2)
        self.assertEqual(self.run_script(videos=self.root / 'missing').returncode, 2)


class VoiceTest(RenderCase):
    """The video is 60.03 s long and the voice 60 s or VOICE_LENGTH, as far as the ffmpeg of the tests knows."""

    def replay(self, recording=(0, 60_000), voice=(0, 60_000), files=None):
        path = self.replays / 'Steve/a.zip'
        path.parent.mkdir(exist_ok=True)
        with zipfile.ZipFile(path, 'w') as archive:
            archive.writestr('metadata.json', '{}')
            times = {name: {'start': 1_800_000_000_000 + start, 'end': 1_800_000_000_000 + end}
                     for name, (start, end) in (('recording', recording), ('voice', voice))}
            for name, content in (files or {'voice.ogg': b'OggS', 'voice.json': json.dumps(times)}).items():
                archive.writestr(name, content)
        return path

    def commands(self):
        return Path(str(self.ffmpeg) + '.log').read_text().splitlines()

    def mixed(self, *options, **env):
        """Renders the replay and returns the command that mixes, or None when the video has no voice."""
        result = self.run_script(*options, **env)
        self.assertEqual(result.returncode, 0, result.stderr)
        video = (self.videos / 'Steve/a.mp4').read_bytes()
        self.assertEqual(sorted(p.name for p in (self.videos / 'Steve').iterdir()), ['a.jpg', 'a.mp4'])
        self.assertEqual(list((self.root / 'tmp').iterdir()), [])
        if video == b'voice':
            self.assertNotIn('no voice', result.stderr)
            return next(line for line in self.commands() if '-filter_complex' in line)
        self.assertTrue(video.startswith(b'web:raw:'))
        self.assertIn('no voice in the video', result.stderr)
        return None

    def test_the_voice_ends_with_the_video(self):
        self.replay()
        command = self.mixed()
        self.assertIn('adelay=30:all=1', command)
        self.assertIn('-c:v copy', command)
        self.assertIn('+faststart', command)

    def test_a_recording_that_took_longer_than_the_replay_is(self):
        self.replay(recording=(0, 62_000), voice=(2_000, 62_000))
        self.assertIn('adelay=30:all=1', self.mixed())
        (self.videos / 'Steve/a.mp4').unlink()
        Path(str(self.ffmpeg) + '.log').unlink()
        self.replay(recording=(0, 62_000), voice=(0, 62_000))
        self.assertIn('atrim=start=1.970,', self.mixed(VOICE_LENGTH='62.00'))

    def test_a_voice_that_ends_before_the_replay(self):
        self.replay(recording=(5_000, 65_000), voice=(0, 60_000))
        self.assertIn('atrim=start=4.970,', self.mixed())

    def test_the_volumes(self):
        self.replay()
        command = self.mixed('--voice-volume', '1.5', '--game-volume', '0.5')
        self.assertIn('[0:a]volume=0.5[game]', command)
        self.assertIn('volume=1.5[voice]', command)

    def test_without_a_voice_the_sound_is_only_copied(self):
        self.replay(files={'c0.flashback': b''})
        result = self.run_script()
        self.assertEqual((result.returncode, result.stderr.count('no voice')), (0, 0))
        command = next(line for line in self.commands() if '+faststart' in line)
        self.assertIn('-map 0 -c copy -movflags', command)
        (self.videos / 'Steve/a.mp4').unlink()
        self.run_script('--game-volume', '0.5')
        self.assertIn('-c copy -af volume=0.5 -c:a aac', self.commands()[-3])

    def test_a_broken_voice(self):
        def broken(**replay):
            self.replay(**replay)
            self.assertIsNone(self.mixed(), replay)
            (self.videos / 'Steve/a.mp4').unlink()
        times = json.dumps({name: {'start': 0, 'end': 60_000} for name in ('recording', 'voice')})
        # Cut off, or with times that make no sense.
        broken(voice=(0, 60_200))
        broken(recording=(60_000, 0))
        for files in ({'voice.ogg': b'OggS'}, {'voice.json': times}, {'voice.ogg': b'OggS', 'voice.json': 'no'},
                      {'voice.ogg': b'OggS', 'voice.json': '[]'}, {'voice.ogg': b'OggS', 'voice.json': '{"recording": {}}'},
                      {'voice.ogg': b'OggS', 'voice.json': times.replace('60000', '"60000"')},
                      {'voice.ogg': b'OggS', 'voice.json': times.replace('60000', 'NaN')},
                      {'voice.ogg': b'OggS', 'voice.json': times.replace('60000', '6' + '0' * 400)},
                      {'voice.ogg': bytes(10_000_001), 'voice.json': times}):
            broken(files=files)

    def test_damaged_bytes_in_the_replay(self):
        path = self.replay()
        path.write_bytes(path.read_bytes().replace(b'OggS', b'OggT', 1))
        self.assertIsNone(self.mixed())

    def test_ffmpeg_cannot_use_the_voice(self):
        self.replay()
        self.assertIsNone(self.mixed(VOICE_FAIL='1'))

    def test_time_is_left_for_the_video_without_the_voice(self):
        self.replay()
        self.assertIsNone(self.mixed('--timeout', '8', VOICE_HANG='1'))
        (self.videos / 'Steve/a.mp4').unlink()
        self.assertIsNone(self.mixed('--timeout', '8', PROBE_HANG='1'))


class ShellTest(unittest.TestCase):
    """render.sh with a docker that only writes down its arguments, on a machine made of files."""

    def setUp(self):
        temp = tempfile.TemporaryDirectory()
        self.addCleanup(temp.cleanup)
        self.root = Path(temp.name)
        for name in ('bin', 'replays', 'videos', 'dev/dri', 'sys/class/drm'):
            (self.root / name).mkdir(parents=True)
        self.log = self.root / 'log'
        self.log.touch()
        self.machine(cores=8)
        self.tool('stat', 'echo 992')

    def tool(self, name, body):
        path = self.root / 'bin' / name
        path.write_text(f'#!/bin/sh\n{body}\n')
        path.chmod(0o755)

    def machine(self, cores):
        self.tool('docker', f'[ "$1" = info ] && echo {cores}; printf "%s " "$@" >>"{self.log}"; echo >>"{self.log}"')

    def card(self, node, driver):
        path = self.root / 'dev/dri' / node
        path.touch()
        device = self.root / 'sys/class/drm' / node / 'device'
        device.mkdir(parents=True)
        (device / 'driver').symlink_to(f'../../../bus/pci/drivers/{driver}')
        return str(path)

    def run_shell(self, **env):
        self.log.write_text('')
        env = {**{k: v for k, v in os.environ.items() if not k.startswith('RENDER_')}, 'RENDER_ROOT': str(self.root),
               'PATH': f'{self.root / "bin"}{os.pathsep}{os.environ["PATH"]}', **env}
        result = subprocess.run(['bash', str(SCRIPT.with_name('render.sh')), str(self.root / 'replays'), str(self.root / 'videos')],
                                env=env, capture_output=True, text=True)
        runs = [line for line in self.log.read_text().splitlines() if line.startswith('run ')]
        return result, runs

    def assert_refused(self, message, **env):
        result, runs = self.run_shell(**env)
        self.assertEqual(result.returncode, 2, env)
        self.assertIn(message, result.stderr)
        self.assertEqual(runs, [])

    def test_the_cpu_draws_unless_asked(self):
        self.card('renderD128', 'amdgpu')
        result, (skins, video) = self.run_shell()
        self.assertEqual(result.returncode, 0, result.stderr)
        self.assertNotIn('--device', skins + video)
        for limit in ('--network none', '--read-only', '--cap-drop ALL', '--cpus 2 ', '--memory 8g ', 'LP_NUM_THREADS=2 '):
            self.assertIn(limit, video)

    def test_a_machine_with_one_core(self):
        self.machine(cores=1)
        self.assertRegex(self.run_shell()[1][1], '--cpus 1 .*LP_NUM_THREADS=1 ')
        self.assertIn('--cpus 0.5 ', self.run_shell(RENDER_CPUS='0.5')[1][1])

    def test_docker_does_not_answer(self):
        self.tool('docker', 'exit 1')
        self.assert_refused('')

    def test_finds_the_graphics_card(self):
        self.card('renderD128', 'nvidia')
        node = self.card('renderD129', 'i915')
        result, (skins, video) = self.run_shell(RENDER_GPU='1')
        self.assertEqual(result.returncode, 0, result.stderr)
        self.assertNotIn('--device', skins)
        self.assertIn(f'--device {node} --group-add 992 -e RENDER_GPU={node} ', video)
        for limit in ('--network none', '--read-only', '--cap-drop ALL'):
            self.assertIn(limit, video)

    def test_a_chosen_graphics_card(self):
        self.card('renderD128', 'amdgpu')
        node = self.card('renderD129', 'amdgpu')
        self.assertIn(f'--device {node} ', self.run_shell(RENDER_GPU=node)[1][1])

    def test_no_usable_graphics_card(self):
        self.assert_refused('No graphics card', RENDER_GPU='1')
        nvidia = self.card('renderD128', 'nvidia')
        self.assert_refused('No graphics card', RENDER_GPU='1')
        self.assert_refused('Not a graphics card of AMD or Intel', RENDER_GPU=nvidia)
        self.assert_refused('Not a graphics card of AMD or Intel', RENDER_GPU=self.card('renderD129', 'nouveau'))
        node = self.card('renderD130', 'amdgpu')
        self.tool('stat', 'exit 1')
        self.assert_refused('', RENDER_GPU=node)

    def test_only_a_render_node_is_passed_on(self):
        dri = Path(self.card('renderD128', 'amdgpu')).parent
        (dri / 'card0').touch()
        for path in ('yes', '/dev/null', f'{dri}/card0', f'{dri}/renderD129', f'{dri}/renderD128/../card0'):
            self.assert_refused('must be 1 or an existing render node', RENDER_GPU=path)


if __name__ == '__main__':
    unittest.main()
