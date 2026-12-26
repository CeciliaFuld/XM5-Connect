"""Music sessions are independent of Sony A5 headset usage and battery events."""
from collections import defaultdict
from datetime import datetime
import json
import re
import uuid

from .sync_protocol import now_ms
from .artwork import cover_key


# Match only the player identity. Historical rows use the executable stem,
# while live SMTC sessions may give us a path or an app ID.
_POTPLAYER = re.compile(
    r"(?:(?:(?:com|net)\.)?(?:daum|kakao)(?:\.android)?\.?)?"
    r"potplayer(?:mini)?(?:x?(?:32|64|86)(?:bit)?)?"
)


def is_potplayer(player):
    name = player.replace("\\", "/").rsplit("/", 1)[-1].rsplit("!", 1)[-1]
    name = name.strip().casefold().removesuffix(".exe")
    return _POTPLAYER.fullmatch(re.sub(r"[ ()_-]", "", name)) is not None


def aligned(play):
    offset = play.get("offsetMs", 0)
    return dict(play, start=play["start"] + offset, end=play["end"] + offset)


def phone_play(row):
    if not isinstance(row, dict) or not isinstance(row.get("id"), str):
        return None
    if not re.fullmatch(r"phone_[0-9a-f-]{36}", row["id"]):
        return None
    if type(row.get("start")) is not int or type(row.get("end")) is not int:
        return None
    if not 0 < row["start"] < row["end"] <= now_ms() + 86460000:
        return None
    play = dict(id=row["id"], start=row["start"], end=row["end"], source="PHONE")
    for field, size in (("title", 120), ("artist", 100), ("album", 100), ("player", 64)):
        if not isinstance(row.get(field), str):
            return None
        play[field] = row[field].strip()[:size]
    return play if play["title"] and play["player"] else None


class MusicLog:
    def __init__(self, db):
        self.db = db
        db.execute("""CREATE TABLE IF NOT EXISTS music(
            address TEXT, id TEXT, stop INTEGER, payload TEXT, PRIMARY KEY(address,id))""")
        self.current = None
        self.last_sample = self.saved = 0
        self.link = self.offset = None
        self.send = None

    def save(self, address, plays):
        with self.db:
            self.db.executemany("""INSERT INTO music VALUES(?,?,?,?)
                ON CONFLICT(address,id) DO UPDATE SET stop=excluded.stop,payload=excluded.payload
                WHERE excluded.stop >= music.stop""",
                [(address, p["id"], p["end"], json.dumps(p, ensure_ascii=False))
                 for p in plays if not is_potplayer(p["player"])])

    def read(self, address):
        rows = self.db.execute("SELECT payload FROM music WHERE address=?", (address,))
        plays = (json.loads(data) for data, in rows)
        return [play for play in plays if not is_potplayer(play["player"])]

    def connect(self, address, offset, send):
        self.link, self.offset, self.send = address, offset, send
        plays = [p for p in self.read(address) if p["source"] == "PC"]
        pending = [p for p in plays if "offsetMs" not in p]
        for play in pending:
            play["offsetMs"] = offset
        if pending:
            self.save(address, pending)
        for i in range(0, len(plays), 4):
            if not send("music5", address=address, rows=[aligned(p) for p in plays[i:i+4]]):
                break

    def sample(self, address, track, now):
        if track and is_potplayer(track["player"]):
            track = None
        old = self.current
        gap = not 0 <= now - self.last_sample <= 3500
        end = self.last_sample if gap else now
        self.last_sample = now
        changed = (gap or not old or old[0] != address or not track or
                   old[1]["player"] != track["player"] or cover_key(old[1]) != cover_key(track))
        if not changed and track.get("durationSec"):
            old[1]["durationSec"] = track["durationSec"]
        if changed:
            self.current = (address, dict(track), now, "pc_" + uuid.uuid4().hex) if address and track else None
        elif now - self.saved < 5000:
            return False
        self.saved = now
        if not old or end <= old[2]:
            return False
        device, song, start, key = old
        play = dict(song, id=key, source="PC", start=start, end=end)
        if self.link == device:
            play["offsetMs"] = self.offset
        self.save(device, [play])
        if self.link == device:
            self.send("music5", address=device, rows=[aligned(play)])
        return True


RECENT_GAP_MS = 30_000


def music_summary(plays, start, end):
    tracks = {}
    sources = defaultdict(int)
    artists = defaultdict(int)
    songs = defaultdict(int)
    names = {}
    recent = []
    limit = end
    for p in sorted(map(aligned, plays), key=lambda p: (p["start"], p["id"]), reverse=True):
        if is_potplayer(p["player"]):
            continue
        begin = max(start, p["start"])
        finish = min(limit, p["end"])
        elapsed = finish - begin
        if elapsed <= 0:
            continue
        source = "电脑" if p["source"] == "PC" else "手机"
        player = source + " · " + p["player"]
        sources[player] += elapsed
        key = (p["title"].lower(), p["artist"].lower())
        tracks.setdefault(key, p)
        names.setdefault(key, " · ".join(filter(None, (p["title"], p["artist"]))))
        songs[key] += elapsed
        if p["artist"]:
            artists[p["artist"]] += elapsed
        # Only adjacent plays can merge, even once the ten visible rows are full.
        if (recent and recent[-1]["start"] == limit and limit - finish <= RECENT_GAP_MS
                and recent[-1]["key"] == (key, player, p["album"])):
            recent[-1]["start"] = begin
            recent[-1]["time"] += elapsed
        elif len(recent) < 10:
            recent.append(dict(start=begin, time=elapsed, key=(key, player, p["album"]), track=p))
        limit = begin
    return tracks, sources, artists, songs, names, recent


def music_report(plays, start, end, duration):
    return report_text(music_summary(plays, start, end), duration)


def report_text(summary, duration):
    _, sources, artists, songs, names, recent = summary
    if not songs:
        return "暂无已识别曲目", "用 XM5 播放 QQ 音乐等应用的歌曲后，这里会显示听歌记录。", ""
    headline = f"{len(songs)} 首 · {duration(sum(songs.values()))}"
    lines = [f"{k}   {duration(sources[k])}" for k in sorted(sources, key=sources.get, reverse=True)]
    lines.append("")
    lines.extend(f"{names[k]}   {duration(songs[k])}" for k in sorted(songs, key=songs.get, reverse=True)[:5])
    if artists:
        lines.append("常听歌手   " + "、".join(sorted(artists, key=artists.get, reverse=True)[:3]))
    history = ["最近听过"]
    for item in recent:
        key, player, album = item["key"]
        stamp = datetime.fromtimestamp(item["start"] / 1000).strftime("%m/%d %H:%M")
        suffix = f"  《{album}》" if album else ""
        history.append(f"{stamp}   {names[key]}{suffix}   {player}   {duration(item['time'])}")
    return headline, "\n".join(lines), "\n".join(history)
