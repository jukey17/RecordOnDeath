#!/usr/bin/env python3
"""Inside the image: render every replay that has no video yet, one at a time, newest first.

  render.py --replays DIR --videos DIR [--skins DIR] [options]

For <path>/<name>.zip below the replays this writes <path>/<name>.jpg (a thumbnail, 5 seconds before the end) and
then <path>/<name>.mp4 below the videos, so an .mp4 means that the replay is done. The index of the video is at its
start, which browsers need for seeking. What was said, if the replay has it, is mixed with the sounds of the game. A
replay that fails gets <name>.failed with the exit code and is not tried again without --retry. The replays are looked
up again after each one, so new ones are rendered in the same run. The two directories may be the same one. Skins are
read from where skins.py put them.

RENDER_LAUNCH, RENDER_FFMPEG replace the commands for tests.
Exit codes: 0 every replay rendered (or nothing to do), 1 a replay failed, 2 usage error.
In .failed: 3 the replay did not open, 4 no video, 5 or 124 timeout, 6 error, 7 no title screen, 8 ffmpeg failed,
137 killed, most likely because the memory ran out.
"""
import argparse
import json
import os
from pathlib import Path
import re
import shutil
import signal
import subprocess
import sys
import tempfile
import time
import zipfile
import zlib

HERE = Path(__file__).resolve().parent
# python3 -I leaves the script directory off sys.path.
sys.path.insert(0, str(HERE))
import replays  # noqa: E402

THUMBNAIL_BEFORE_END = 5.0
# Reserved from the limit of a replay for ffmpeg (seconds each for a replay of 60 s).
POST_PROCESSING = 60
# The size of the window, which nobody sees. The video has a size of its own; a small window only makes the time until
# the export shorter, because the client also draws while it opens the replay.
WINDOW = (320, 240)
# Exit codes of a client that got SIGKILL: launch.py was killed, or passed on the -9 of the client, or a shell did.
KILLED = (-9, 247, 137)
# Passed on to the client, which checks them (Settings.java).
CLIENT_OPTIONS = ('camera', 'back', 'up', 'pitch', 'fps', 'bitrate')
# In a replay, written by the plugin (Voice.java), with the most bytes that they may have.
VOICE, VOICE_TIMES = ('voice.ogg', 10_000_000), ('voice.json', 10_000)
# Seconds by which the length of the voice may differ from its times before it counts as broken: ffmpeg rounds it.
VOICE_TOLERANCE = 0.1
AAC = ('-c:a', 'aac', '-b:a', '192k')


def log(message):
    print(f'render: {message}', flush=True)


def warn(message):
    print(f'render: warning: {message}', file=sys.stderr, flush=True)


def run_group(cmd, timeout):
    """Run cmd in its own process group; kill the whole group when it outlives timeout. Returns the exit code."""
    process = subprocess.Popen(cmd, start_new_session=True)
    try:
        return process.wait(timeout=timeout)
    except subprocess.TimeoutExpired:
        os.killpg(process.pid, signal.SIGKILL)
        process.wait()
        return 124
    except BaseException:
        os.killpg(process.pid, signal.SIGKILL)
        process.wait()
        raise


def launch_command(replay, output, game_dir, timeout, skins, args):
    properties = {'input': replay, 'output': output, 'timeout': timeout, 'width': args.width, 'height': args.height}
    properties.update((name, getattr(args, name)) for name in CLIENT_OPTIONS if getattr(args, name) is not None)
    if skins:
        properties['skins'] = skins
    properties = [f'-Drecordondeath.video.{name}={value}' for name, value in properties.items()]
    override = os.environ.get('RENDER_LAUNCH')
    if override:
        return [override, str(replay), str(output), *properties]
    return ['python3', '-I', str(HERE / 'launch.py'), 'run', '--cache', '/opt/client', '--game-dir', str(game_dir),
            '--java', shutil.which('java') or 'java', '--mod', str(HERE / 'record-on-death-video.jar'), '--os', 'linux',
            '--width', str(WINDOW[0]), '--height', str(WINDOW[1]), '--', *properties]


def ffmpeg(*args):
    return [os.environ.get('RENDER_FFMPEG', 'ffmpeg'), '-hide_banner', *map(str, args)]


def duration(path, timeout, *options):
    """Seconds of a video or a sound, read from the report of ffmpeg -i."""
    result = subprocess.run(ffmpeg(*options, '-i', path), capture_output=True, text=True, timeout=timeout)
    match = re.search(r'Duration: (\d+):(\d\d):(\d\d(?:\.\d+)?)', result.stderr)
    if not match:
        raise ValueError(f'no duration in {path.name}')
    hours, minutes, seconds = match.groups()
    return int(hours) * 3600 + int(minutes) * 60 + float(seconds)


def write_new(target, write):
    """Fill a new hidden file next to target with write(file), then rename it over target: nobody sees a part of it."""
    fd, tmp = tempfile.mkstemp(prefix='.render-', suffix='.tmp', dir=target.parent)
    try:
        with os.fdopen(fd, 'wb') as f:
            write(f)
        os.chmod(tmp, 0o644)
        os.replace(tmp, target)
    except BaseException:
        try:
            os.unlink(tmp)
        except FileNotFoundError:
            pass
        raise


def publish(source, target):
    def copy(f):
        with open(source, 'rb') as src:
            shutil.copyfileobj(src, f)
    write_new(target, copy)


def render(replay, video, skins, args):
    """Render one replay within args.timeout seconds in all. Returns 0 on success, otherwise an exit code to record."""
    started = time.monotonic()
    deadline = started + args.timeout

    def remaining():
        return max(1.0, deadline - time.monotonic())
    with tempfile.TemporaryDirectory(prefix='render-') as tmp:
        tmp = Path(tmp)
        raw, web, thumb, voice = (tmp / name for name in ('raw.mp4', 'web.mp4', 'thumb.jpg', 'voice.ogg'))
        client_timeout = max(10, args.timeout - POST_PROCESSING)
        # The client stops itself at its own deadline; this is the backstop for a hung client.
        rc = run_group(launch_command(replay, raw, tmp / 'game', client_timeout, skins, args), remaining())
        if rc in KILLED:
            warn('the client was killed, most likely because the memory ran out: see RENDER_MEMORY in README.md')
            return 137
        if rc != 0:
            return rc
        client_done = time.monotonic()
        if not replays.is_file(raw):
            return 4
        rc = finish(replay, raw, web, voice, remaining, args)
        if rc != 0 or not replays.is_file(web):
            warn(f'ffmpeg failed for {replay} (exit {rc})')
            return 124 if rc == 124 else 8
        try:
            at = max(0.0, duration(web, remaining()) - THUMBNAIL_BEFORE_END)
            rc = run_group(ffmpeg('-loglevel', 'error', '-ss', f'{at:.2f}', '-i', web, '-frames:v', '1', '-vf', 'scale=640:-2',
                                  '-q:v', '4', thumb), remaining())
            if rc != 0 or not replays.is_file(thumb):
                raise ValueError(f'ffmpeg exit {rc}')
            publish(thumb, video.with_name(video.stem + '.jpg'))
        except (OSError, ValueError, subprocess.SubprocessError) as exc:
            # The video is still worth having without a thumbnail.
            warn(f'thumbnail failed for {replay}: {exc}')
        publish(web, video)
        log(f'times: client {client_done - started:.1f} s ffmpeg {time.monotonic() - client_done:.1f} s')
    return 0


def read_entry(archive, entry):
    name, limit = entry
    with archive.open(name) as f:
        # Not more, whatever size the archive claims.
        content = f.read(limit + 1)
    if len(content) > limit:
        raise ValueError(f'{name} is too large')
    return content


def extract_voice(replay, target, timeout):
    """Write what was said during the replay to target. Returns how many seconds before the end of the replay it starts
    and how many seconds the recording took, or None when the replay has no voice. Raises ValueError when it is broken."""
    try:
        with zipfile.ZipFile(replay) as archive:
            if not {VOICE[0], VOICE_TIMES[0]} & set(archive.namelist()):
                return None
            times = json.loads(read_entry(archive, VOICE_TIMES))
            target.write_bytes(read_entry(archive, VOICE))
        (start, end), (voice_start, voice_end) = ([times[name][at] / 1000 for at in ('start', 'end')] for name in ('recording', 'voice'))
    except (KeyError, TypeError, ArithmeticError, EOFError, RuntimeError, zipfile.BadZipFile, zlib.error) as exc:
        raise ValueError(f'{type(exc).__name__}: {exc}') from exc
    # The end may be cut off, which ffmpeg does not mind.
    length = duration(target, timeout, '-f', 'ogg')
    if not (start < end and abs(voice_end - voice_start - length) <= VOICE_TOLERANCE):
        raise ValueError(f'{length:.2f} s long, which does not fit its times')
    return end - voice_start, end - start


def mix(video_length, before_end, args):
    """The filter that puts the voice into the sounds of the game. Both end together, because the death is at the end. A
    slow server makes the recording take longer than the replay is, so the voice may begin before the video."""
    at = video_length - before_end
    move = f'adelay={at * 1000:.0f}:all=1' if at >= 0 else f'atrim=start={-at:.3f},asetpts=PTS-STARTPTS'
    # The limiter prevents distortion where both are loud. Without level=0 it would also make everything louder.
    return (f'[0:a]volume={args.game_volume}[game];[1:a]aformat=sample_rates=48000:channel_layouts=stereo,{move},volume={args.voice_volume}[voice];'
            '[game][voice]amix=inputs=2:duration=first:normalize=0,alimiter=limit=0.95:level=0:latency=1[sound]')


def finish(replay, raw, web, voice, remaining, args):
    """Write the video for the web from what the client wrote, with the voice if there is one. The picture is copied.
    Returns the exit code of ffmpeg."""
    def run(inputs, sound, timeout):
        return run_group(ffmpeg('-loglevel', 'error', '-y', '-i', raw, *inputs, *sound, '-movflags', '+faststart', web), timeout)
    # Half of the time is for the voice, so enough is left for the video without it.
    voice_deadline = time.monotonic() + remaining() / 2

    def voice_remaining():
        return max(1.0, voice_deadline - time.monotonic())
    try:
        found = extract_voice(replay, voice, voice_remaining())
        if found:
            before_end, took = found
            length = duration(raw, voice_remaining())
            rc = run(['-xerror', '-f', 'ogg', '-i', voice],
                     ['-filter_complex', mix(length, before_end, args), '-map', '0:v', '-map', '[sound]', '-c:v', 'copy', *AAC], voice_remaining())
            if rc == 0 and replays.is_file(web):
                log(f'voice: the recording took {took:.1f} s, the video has {length:.1f} s')
                return 0
            raise ValueError(f'ffmpeg exit {rc}')
    except (OSError, ValueError, subprocess.SubprocessError) as exc:
        warn(f'no voice in the video of {replay}: {exc}')
    if args.game_volume != 1:
        return run([], ['-map', '0', '-c', 'copy', '-af', f'volume={args.game_volume}', *AAC], remaining())
    return run([], ['-map', '0', '-c', 'copy'], remaining())


def next_replay(args, attempted):
    for clip in replays.find(args.replays):
        video = args.videos / clip.with_name(clip.stem + '.mp4')
        failed = video.with_name(video.stem + '.failed')
        if clip not in attempted and not replays.is_file(video) and (args.retry or not replays.is_file(failed)):
            return clip, video, failed
    return None


def volume(text):
    value = float(text)
    if not 0 <= value <= 10:
        raise argparse.ArgumentTypeError('must be from 0 to 10')
    return value


def parse(argv):
    parser = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    replays.add_arguments(parser)
    parser.add_argument('--videos', type=Path, required=True)
    parser.add_argument('--skins', type=Path, help='directory written by skins.py; without it players have the default skins')
    parser.add_argument('--camera', choices=('third', 'first'), help='from behind the player (default), or through their eyes')
    parser.add_argument('--back', type=float, help='blocks between the player and the camera behind them, default 4')
    parser.add_argument('--up', type=float, help='blocks from the eyes of the player up to the camera, default 0.5')
    parser.add_argument('--pitch', type=float, help='degrees that the camera looks further down than the player, default 0')
    parser.add_argument('--width', type=int, default=1280)
    parser.add_argument('--height', type=int, default=720)
    parser.add_argument('--fps', type=int, help='default 30')
    parser.add_argument('--bitrate', type=int, help='bits per second, default 6000000')
    parser.add_argument('--voice-volume', type=volume, default=1.0, help='of what was said, from 0 to 10, default 1')
    parser.add_argument('--game-volume', type=volume, default=1.0, help='of the sounds of the game, from 0 to 10, default 1')
    parser.add_argument('--timeout', type=int, default=900, help='seconds for one replay, default 900')
    parser.add_argument('--retry', action='store_true', help='try the replays that failed before again')
    args = parser.parse_args(argv)
    if args.timeout <= 0:
        parser.error('--timeout must be positive')
    for directory in (args.replays, args.videos):
        if not directory.is_dir():
            parser.error(f'not a directory: {directory}')
    return args


def main(argv=None):
    args = parse(argv)
    attempted = set()
    failures = 0
    while (found := next_replay(args, attempted)) is not None:
        clip, video, marker = found
        attempted.add(clip)
        skins = args.skins / clip.with_suffix('') if args.skins else None
        if skins and not skins.is_dir():
            warn(f'no saved skins for {clip}; the default skins are used')
            skins = None
        log(f'rendering {clip}')
        try:
            video.parent.mkdir(parents=True, exist_ok=True)
            rc = render(args.replays / clip, video, skins, args)
        except (OSError, ValueError, subprocess.SubprocessError) as exc:
            warn(f'{clip}: {exc}')
            rc = 6
        if rc == 0:
            marker.unlink(missing_ok=True)
            log(f'rendered {clip}')
            continue
        failures += 1
        warn(f'failed to render {clip} (exit {rc})')
        try:
            write_new(marker, lambda f: f.write(f'exit={rc}\n'.encode()))
        except OSError as exc:
            warn(f'failure marker not written for {clip}: {exc}')
    log(f'done: {len(attempted) - failures} rendered, {failures} failed')
    return 1 if failures else 0


if __name__ == '__main__':
    sys.exit(main())
