"""Which replays to work on: shared by skins.py and render.py."""
import os
from pathlib import Path
import stat


def add_arguments(parser):
    parser.add_argument('--replays', type=Path, required=True,
                        help='directory with the replays (.zip), in it or in any directory below')


def is_file(path):
    try:
        return stat.S_ISREG(path.lstat().st_mode)
    except OSError:
        return False


def find(root):
    """The replays below root, as paths relative to it, newest first. Links are not followed."""
    if not root.is_dir():
        raise ValueError(f'not a directory: {root}')
    found = {}
    for directory, _, files in os.walk(root):
        for name in files:
            path = Path(directory) / name
            if name.endswith('.zip') and is_file(path):
                found[path.relative_to(root)] = path.stat().st_mtime
    return sorted(found, key=lambda path: (-found[path], str(path)))
