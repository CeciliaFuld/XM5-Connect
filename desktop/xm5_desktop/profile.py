"""Shared per-user data, independent of the package that started the process."""
from contextlib import closing
from pathlib import Path
import shutil
import sqlite3
from tempfile import TemporaryDirectory

from PySide6.QtCore import QLockFile


def prepare_profile(home: Path, legacy: Path) -> Path:
    # MSIX may redirect AppData, including SQLite journals and QSettings temp
    # files. Keep the entire profile, including the instance lock, outside it.
    profile = home / ".xm5-connect"
    if profile.is_dir():
        return profile
    if not legacy.is_dir():
        profile.mkdir(exist_ok=True)
        return profile

    old_lock = QLockFile(str(legacy / "xm5.lock"))
    old_lock.setStaleLockTime(0)
    if not old_lock.tryLock(0):
        raise OSError("旧版正在运行或数据目录被占用，请退出旧版后重试。")
    try:
        if profile.is_dir():
            return profile
        # Publish only a complete, checked copy. Leave the old profile intact.
        with TemporaryDirectory(dir=home, prefix=".xm5-migrate-") as temp:
            staged = Path(temp) / "profile"
            staged.mkdir()
            source = legacy / "history5.sqlite"
            if source.is_file():
                with closing(sqlite3.connect(source.as_uri() + "?mode=ro", uri=True)) as original, \
                        closing(sqlite3.connect(staged / source.name)) as copy:
                    original.backup(copy)
                    if copy.execute("PRAGMA quick_check").fetchall() != [("ok",)]:
                        raise sqlite3.DatabaseError("历史库校验失败")
            for name in ("settings.ini", "connection.log"):
                if (legacy / name).is_file():
                    shutil.copy2(legacy / name, staged / name)
            if (legacy / "covers").is_dir():
                shutil.copytree(legacy / "covers", staged / "covers")
            staged.rename(profile)
        return profile
    finally:
        old_lock.unlock()
