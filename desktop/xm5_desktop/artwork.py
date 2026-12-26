"""Public media thumbnails and a local index of QQ Music cache filenames."""
import asyncio
import base64
from collections import defaultdict
import hashlib
from pathlib import Path
import re
import time
import unicodedata

from PySide6.QtCore import QBuffer, QIODevice, QSize, Qt, QSaveFile
from PySide6.QtGui import QImageReader


def cover_key(track):
    identity = "\n".join(track[field].strip().lower() for field in ("title", "artist", "album"))
    return hashlib.sha256(identity.encode("utf8")).hexdigest()


def normalized(value):
    return "".join(c for c in unicodedata.normalize("NFKC", value).lower() if c.isalnum())


class QQIndex:
    """Do not open the QQ database or lyric files. Ambiguous albums stay unmatched."""

    def __init__(self, roots=None):
        if roots is None:
            roots = [Path("D:/QQMusicCache"), Path("C:/QQMusicCache"), Path.home() / "Music/QQMusicCache"]
        self.roots = roots
        self.pictures = {}
        self.albums = defaultdict(set)
        self.next_scan = 0

    def scan(self):
        if time.monotonic() < self.next_scan:
            return
        self.next_scan = time.monotonic() + 90
        self.pictures.clear()
        self.albums.clear()
        for root in self.roots:
            try:
                for path in (root / "QQMusicPicture").glob("*.jpg"):
                    match = re.fullmatch(r"(.+)_(\d+)", path.stem)
                    if match:
                        key = normalized(match[1])
                        if key not in self.pictures or int(match[2]) > self.pictures[key][0]:
                            self.pictures[key] = int(match[2]), path
                for path in (root / "QQMusicLyricNew").glob("*.qrc"):
                    match = re.fullmatch(r"(.+?) - (.+) - (\d+) - (.+)_qm(?:ts)?", path.stem)
                    if match:
                        artist, title, seconds, album = match.groups()
                        self.albums[normalized(artist), normalized(title)].add((album, int(seconds)))
            except OSError:
                continue

    def find(self, track):
        artist, title = normalized(track["artist"]), normalized(track["title"])
        if not artist or not title:
            return None
        self.scan()
        album = normalized(track["album"])
        if not album:
            entries = self.albums.get((artist, title), ())
            duration = track.get("durationSec")
            albums = {normalized(name) for name, seconds in entries
                      if not duration or abs(seconds - duration) <= 2}
            if len(albums) != 1:
                return None
            album = albums.pop()
        if not album:
            return None
        return self.pictures.get(artist + album, (None, None))[1]


def is_music_placeholder(image):
    """Match QQ Music's grey note, including the cutout, after JPEG compression."""
    if image.width() != image.height():
        return False
    for level, points in (
        (51, ((10, 10), (90, 10), (10, 90), (90, 90), (50, 35), (44, 64), (56, 64))),
        (91, ((34, 42), (66, 42), (34, 57), (66, 57), (40, 50), (62, 50))),
    ):
        for x, y in points:
            color = image.pixelColor(x * image.width() // 100, y * image.height() // 100)
            if any(abs(value - level) > 10 for value in color.getRgb()[:3]):
                return False
    return True


def thumbnail(data):
    if not data or len(data) > 5_000_000:
        return None
    source = QBuffer()
    source.setData(data)
    source.open(QIODevice.ReadOnly)
    reader = QImageReader(source)
    if bytes(reader.format()).lower() not in (b"jpeg", b"png", b"webp"):
        return None
    size = reader.size()
    if min(size.width(), size.height()) < 32 or max(size.width(), size.height()) > 4096:
        return None
    reader.setScaledSize(size.scaled(QSize(200, 200), Qt.KeepAspectRatio))
    image = reader.read()
    if image.isNull() or is_music_placeholder(image):
        return None
    for quality in (84, 68, 50, 48):
        if quality == 48:
            image = image.scaled(144, 144, Qt.KeepAspectRatio, Qt.SmoothTransformation)
        out = QBuffer()
        out.open(QIODevice.WriteOnly)
        if image.save(out, "JPEG", quality) and out.size() <= 9000:
            return bytes(out.data())
    return None


async def read_thumbnail(reference, key, emit):
    try:
        from winrt.windows.storage.streams import DataReader
        with await asyncio.wait_for(reference.open_read_async(), 2) as stream:
            if not 0 < stream.size <= 5_000_000:
                return
            with DataReader(stream) as reader:
                if await asyncio.wait_for(reader.load_async(stream.size), 2) != stream.size:
                    return
                data = bytearray(stream.size)
                reader.read_bytes(data)
        emit("thumbnail", (key, bytes(data)))
    except (OSError, RuntimeError, ValueError, AttributeError, TypeError, ImportError):
        return False
    return True


class Covers:
    def __init__(self, folder):
        self.folder = folder
        folder.mkdir(exist_ok=True)
        self.index = QQIndex()
        self.missing = {}
        self.pending = {}
        self.offered = {}
        self.retry = {}
        self.address = None
        self.checked = {}

    def usable(self, path):
        # Older versions cached the player's temporary note as a permanent cover.
        try:
            stat = path.stat()
            if not 0 < stat.st_size <= 9000:
                return False
            stamp = (stat.st_mtime_ns, stat.st_size)
            if path not in self.checked or self.checked[path][0] != stamp:
                reader = QImageReader(str(path))
                size = reader.size()
                if not (32 <= size.width() <= 200 and 32 <= size.height() <= 200):
                    return False
                image = reader.read()
                self.checked[path] = (stamp, not image.isNull() and not is_music_placeholder(image))
            return self.checked[path][1]
        except OSError:
            return False

    def link(self, address):
        self.address = address
        self.pending.clear()
        self.offered.clear()
        self.retry.clear()

    def save(self, key, data):
        if not re.fullmatch("[0-9a-f]{64}", key):
            return False
        path = self.folder / (key + ".jpg")
        if self.usable(path):
            return False
        image = thumbnail(data)
        if not image:
            return False
        file = QSaveFile(str(path))
        if not file.open(QIODevice.WriteOnly) or file.write(image) != len(image) or not file.commit():
            return False
        self.missing.pop(key, None)
        self.checked.pop(path, None)
        self.offered.pop(key, None)
        return True

    def lookup(self, track):
        key = cover_key(track)
        path = self.folder / (key + ".jpg")
        if self.usable(path):
            return path
        if track["player"] == "QQ 音乐" and time.monotonic() >= self.missing.get(key, 0):
            self.missing[key] = time.monotonic() + 90
            cached = self.index.find(track)
            try:
                if cached and cached.stat().st_size <= 5_000_000 and self.save(key, cached.read_bytes()):
                    return path
            except OSError:
                pass
        return None

    def enqueue(self, tracks):
        for track in tracks:
            key = cover_key(track)
            if key not in self.offered or time.monotonic() >= self.retry.get(key, float("inf")):
                self.pending.setdefault(key, track)

    def tick(self, send):
        if not self.pending:
            return
        key = next(iter(self.pending))
        track = self.pending.pop(key)
        exists = self.lookup(track) is not None
        if self.address and send("coverCheck", key=key, address=self.address, has=exists, id=track["id"]):
            self.offered[key] = exists
            if exists:
                self.retry.pop(key, None)
            else:
                self.retry[key] = time.monotonic() + 90

    def receive(self, msg, send):
        key = msg.get("key")
        if not self.address or msg.get("address") != self.address or not isinstance(key, str) or key not in self.offered:
            return False
        if msg["op"] == "coverNeed" and self.offered[key]:
            try:
                data = (self.folder / (key + ".jpg")).read_bytes()
                if len(data) <= 9000:
                    send("coverData", address=self.address, key=key, id=msg.get("id"), data=base64.b64encode(data).decode("ascii"))
            except OSError:
                pass
        elif msg["op"] == "coverData":
            content = msg.get("data")
            if isinstance(content, str) and len(content) <= 12000:
                try:
                    return self.save(key, base64.b64decode(content, validate=True))
                except ValueError:
                    pass
        return False
