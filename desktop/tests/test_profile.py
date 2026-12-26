from contextlib import closing
from pathlib import Path
import sqlite3
import tempfile
import unittest

from PySide6.QtCore import QLockFile
from xm5_desktop.profile import prepare_profile


class ProfileTests(unittest.TestCase):
    def setUp(self):
        temp = tempfile.TemporaryDirectory()
        self.addCleanup(temp.cleanup)
        self.home = Path(temp.name)
        self.legacy = self.home / "Local" / "XM5 Connect"
        self.legacy.mkdir(parents=True)

    def test_different_launchers_share_history_and_do_not_resurrect_old_settings(self):
        (self.legacy / "settings.ini").write_text("paired")
        (self.legacy / "covers").mkdir()
        (self.legacy / "covers" / "song.jpg").write_bytes(b"cover")
        with closing(sqlite3.connect(self.legacy / "history5.sqlite")) as source:
            source.execute("PRAGMA journal_mode=WAL")
            source.execute("CREATE TABLE music(id TEXT PRIMARY KEY)")
            source.execute("INSERT INTO music VALUES('pc_1')")
            source.commit()
            active = prepare_profile(self.home, self.legacy)
        self.assertEqual((active / "settings.ini").read_text(), "paired")
        self.assertEqual((active / "covers" / "song.jpg").read_bytes(), b"cover")
        (active / "settings.ini").write_text("unpaired")
        redirected = self.home / "LocalCache" / "XM5 Connect"
        redirected.mkdir(parents=True)
        (redirected / "settings.ini").write_text("stale")
        other = prepare_profile(self.home, redirected)
        self.assertEqual(other, active)
        self.assertEqual((other / "settings.ini").read_text(), "unpaired")
        with closing(sqlite3.connect(other / "history5.sqlite")) as db:
            self.assertEqual(db.execute("SELECT id FROM music").fetchall(), [("pc_1",)])

    def test_occupied_or_corrupt_legacy_does_not_publish_a_blank_profile(self):
        lock = QLockFile(str(self.legacy / "xm5.lock"))
        self.assertTrue(lock.tryLock(0))
        with self.assertRaises(OSError):
            prepare_profile(self.home, self.legacy)
        lock.unlock()
        (self.legacy / "history5.sqlite").write_bytes(b"broken database")
        with self.assertRaises(sqlite3.DatabaseError):
            prepare_profile(self.home, self.legacy)
        self.assertFalse((self.home / ".xm5-connect").exists())
