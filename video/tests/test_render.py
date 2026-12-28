import os
from pathlib import Path
import subprocess
import sys
import tempfile
import time
import unittest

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

# Copies for +faststart, reports a duration for "-i <file>" alone, writes a frame for -frames:v.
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
    Path(args[-1]).write_bytes(b'web:' + Path(args[args.index('-i') + 1]).read_bytes())
elif '-frames:v' in args:
    if os.environ.get('THUMB_FAIL') == '1':
        sys.exit(1)
    Path(args[-1]).write_bytes(b'jpeg')
else:
    print('  Duration: 00:01:00.03, start: 0.000000, bitrate: 5566 kb/s', file=sys.stderr)
    sys.exit(1)
'''


class RenderTest(unittest.TestCase):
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

    def test_usage_errors(self):
        for options in (['--timeout', '0'], ['--camera', 'side']):
            self.assertEqual(self.run_script(*options).returncode, 2)
        self.assertEqual(self.run_script(videos=self.root / 'missing').returncode, 2)


class ShellTest(unittest.TestCase):
    """render.sh with a docker that only writes down its arguments."""

    def setUp(self):
        temp = tempfile.TemporaryDirectory()
        self.addCleanup(temp.cleanup)
        self.root = Path(temp.name)
        for name in ('bin', 'replays', 'videos'):
            (self.root / name).mkdir()
        self.log = self.root / 'log'
        self.log.touch()
        for name, body in {'docker': f'printf "%s " "$@" >>"{self.log}"; echo >>"{self.log}"', 'stat': 'echo 992'}.items():
            tool = self.root / 'bin' / name
            tool.write_text(f'#!/bin/sh\n{body}\n')
            tool.chmod(0o755)

    def run_shell(self, **env):
        env = {**{k: v for k, v in os.environ.items() if not k.startswith('RENDER_')},
               'PATH': f'{self.root / "bin"}{os.pathsep}{os.environ["PATH"]}', **env}
        result = subprocess.run(['bash', str(SCRIPT.with_name('render.sh')), str(self.root / 'replays'), str(self.root / 'videos')],
                                env=env, capture_output=True, text=True)
        runs = [line for line in self.log.read_text().splitlines() if line.startswith('run ')]
        return result, runs

    def test_without_a_graphics_card(self):
        result, runs = self.run_shell()
        self.assertEqual(result.returncode, 0, result.stderr)
        self.assertEqual(len(runs), 2)
        self.assertNotIn('--device', ' '.join(runs))

    def test_only_the_render_container_gets_the_graphics_card(self):
        result, (skins, video) = self.run_shell(RENDER_GPU='/dev/dri/renderD128')
        self.assertEqual(result.returncode, 0, result.stderr)
        self.assertNotIn('--device', skins)
        self.assertIn('--device /dev/dri/renderD128 --group-add 992 -e RENDER_GPU=/dev/dri/renderD128 ', video)
        for limit in ('--network none', '--read-only', '--cap-drop ALL'):
            self.assertIn(limit, video)

    def test_a_wrong_graphics_card_is_refused(self):
        for path in ('/dev/null', '/dev/dri/card0', '/dev/dri/renderD128/../card0', str(self.log)):
            result, runs = self.run_shell(RENDER_GPU=path)
            self.assertEqual(result.returncode, 2, path)
            self.assertEqual(runs, [])
        (self.root / 'bin/stat').write_text('#!/bin/sh\nexit 1\n')
        self.assertEqual(self.run_shell(RENDER_GPU='/dev/dri/renderD128')[0].returncode, 2)


if __name__ == '__main__':
    unittest.main()
