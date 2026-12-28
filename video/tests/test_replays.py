import os
from pathlib import Path
import sys
import tempfile
import unittest

sys.path.insert(0, str(Path(__file__).resolve().parents[1]))
import replays  # noqa: E402


class ReplaysTest(unittest.TestCase):
    def setUp(self):
        temp = tempfile.TemporaryDirectory()
        self.addCleanup(temp.cleanup)
        self.root = Path(temp.name) / 'clips'
        self.root.mkdir()

    def clip(self, name, time=1):
        path = self.root / name
        path.parent.mkdir(parents=True, exist_ok=True)
        path.write_bytes(b'zip')
        os.utime(path, (time, time))

    def test_finds_every_replay_newest_first(self):
        self.clip('a.zip', 1)
        self.clip('Steve/b.zip', 3)
        self.clip('.Bedrock/x/c.zip', 2)
        self.clip('Steve/d.zip.tmp')
        self.clip('Steve/e.txt')
        (self.root / 'Steve/f.zip').symlink_to(self.root / 'a.zip')
        (self.root / 'link').symlink_to(self.root / 'Steve')
        self.assertEqual([str(path) for path in replays.find(self.root)], ['Steve/b.zip', '.Bedrock/x/c.zip', 'a.zip'])
        with self.assertRaises(ValueError):
            replays.find(self.root / 'missing')


if __name__ == '__main__':
    unittest.main()
