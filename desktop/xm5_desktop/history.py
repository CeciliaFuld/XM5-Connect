"""XM5 observations. Only headset A5 frames establish playback."""
from collections import defaultdict
from datetime import datetime, timedelta
import json
import socket
from pathlib import Path
import sqlite3
from .studio import DropChoice
from .music import MusicLog, music_summary, report_text, phone_play
from .artwork import Covers
from .sync_protocol import now_ms
import uuid

from PySide6.QtCore import Qt, QTimer, QPointF
from PySide6.QtGui import QColor, QPainter, QPen, QLinearGradient, QPainterPath, QPixmap
from PySide6.QtWidgets import (QApplication, QLabel, QWidget, QPushButton, QSizePolicy,
                               QVBoxLayout, QHBoxLayout, QFrame)


def merged(rows):
    starts = defaultdict(list)
    ends = defaultdict(list)
    for row in rows:
        if row.get("offsetMs"):
            row = dict(row,start=row["start"]+row["offsetMs"],end=row["end"]+row["offsetMs"])
        if row["end"] > row["start"]:
            starts[row["start"]].append(row)
            ends[row["end"]].append(row["id"])

    def rank(row):
        return (row["playing"] is True, row["playing"] is not None,
                row["origin"] != "BATTERY", row["source"] != "UNKNOWN", row["start"], row["id"])

    active = {}
    previous = None
    for stamp in sorted(starts.keys() | ends.keys()):
        if active:
            best = max(active.values(), key=rank)
            power = max((r for r in active.values() if r["battery"] is not None), key=rank, default=best)
            yield dict(best, start=previous, end=stamp, battery=power["battery"], charging=power["charging"])
        for key in ends[stamp]:
            del active[key]
        for row in starts[stamp]:
            active[row["id"]] = row
        previous = stamp


class Store:
    def __init__(self, path):
        self.db = sqlite3.connect(path)
        self.db.execute("""CREATE TABLE IF NOT EXISTS observations(
            address TEXT, id TEXT, stop INTEGER, payload TEXT, PRIMARY KEY(address,id))""")

    def save(self, address, rows):
        with self.db:
            self.db.executemany("""INSERT INTO observations VALUES(?,?,?,?)
                ON CONFLICT(address,id) DO UPDATE SET stop=excluded.stop,payload=excluded.payload
                WHERE excluded.stop >= observations.stop""",
                [(address, r["id"], r["end"], json.dumps(r)) for r in rows])

    def read(self, address):
        return [json.loads(data) for data, in self.db.execute(
            "SELECT payload FROM observations WHERE address=?", (address,))]


def phone_row(row):
    if not isinstance(row, dict) or not isinstance(row.get("id"), str) or not 0 < len(row["id"]) <= 128:
        return False
    if row.get("origin") == "BATTERY":
        if row.get("playing") is not None or row["id"].startswith("a5_pc_"):
            return False
    elif row.get("origin") != "PHONE" or not row["id"].startswith("a5_phone_"):
        return False
    return (all(type(row.get(k)) is int for k in ("start","end","level"))
            and 0 < row["start"] <= row["end"] <= now_ms()+60000
            and all(k in row and (row[k] is None or type(row[k]) is bool) for k in ("charging","playing"))
            and "battery" in row and (row["battery"] is None or
                type(row["battery"]) is int and 0 <= row["battery"] <= 100)
            and row.get("source") in ("PHONE","PC","UNKNOWN","OTHER","")
            and all(isinstance(row.get(k),str) for k in ("mode","codec","eq")))


def duration(ms):
    if 0 < ms < 1000:
        return "不足 1 秒"
    sec = ms // 1000
    return f"{sec//3600} 小时 {sec//60%60} 分 {sec%60} 秒" if sec >= 3600 else f"{sec//60} 分 {sec%60} 秒"


def battery_points(rows):
    """Ordered endpoints; an unobserved interval is drawn with reduced contrast."""
    points = []
    for row in rows:
        level = row["battery"]
        if level is None or row["end"] <= row["start"]:
            continue
        start = row["start"]
        if points and points[-1][0] == start:
            # Adjacent measurements share the timestamp where the level changed.
            points[-1] = (start, level, points[-1][2])
        else:
            points.append((start, level, None))
        points.append((row["end"], level, bool(row["charging"])))
    if len(points) < 3:
        return points

    # Playback changes and checkpoints often repeat one integer reading.
    # Keep the real gap and charging boundaries, but omit intermediate
    # samples on the same level so they do not create little staircases.
    span = points[-1][0] - points[0][0]
    result = [points[0]]
    for i, (stamp, level, state) in enumerate(points[1:-1], 1):
        next_state = points[i + 1][2]
        if (level != result[-1][1] or state != next_state or state is None
                or stamp - result[-1][0] >= span * .12):
            result.append((stamp, level, state))
    result.append(points[-1])
    return result


class BatteryPlot(QWidget):
    def __init__(self):
        super().__init__()
        self.setMinimumHeight(250)
        self.rows = []
        self.points = []
        self.accent = QColor("#e8e2d6")

    def paintEvent(self, event):
        points = self.points
        with QPainter(self) as painter:
            painter.setRenderHint(QPainter.Antialiasing)
            painter.setPen(QColor("#9c9ca3"))
            if len(points) < 2:
                painter.drawText(self.rect(), Qt.AlignCenter, "暂无电量记录")
                return
            start, end = points[0][0], points[-1][0]
            width = self.width() - 52
            height = self.height() - 64
            peak = max(value for _, value, _ in points)
            low = min(value for _, value, _ in points) // 10 * 10
            high = min(100, max(low + 20, (peak + 9) // 10 * 10))
            low = min(low, high - 20)
            for level in (low, (low + high) // 2, high):
                y = 10 + height * (high - level) // (high - low)
                painter.setPen(QColor("#9c9ca3"))
                painter.drawText(0, y + 5, f"{level}%")
                painter.setPen(QColor("#29292e"))
                painter.drawLine(46, y, width + 46, y)

            coords = [(46 + width * (stamp - start) / (end - start),
                       10 + height * (high - level) / (high - low)) for stamp, level, _ in points]
            slopes = [(y2 - y1) / (x2 - x1) for (x1, y1), (x2, y2) in zip(coords, coords[1:])]
            tangents = [0.0]
            for before, after in zip(slopes, slopes[1:]):
                tangents.append(0.0 if before * after <= 0 else 2 * before * after / (before + after))
            tangents.append(0.0)
            area = QPainterPath(QPointF(*coords[0]))
            for i, (x2, y2) in enumerate(coords[1:]):
                x1, y1 = coords[i]
                step = (x2 - x1) / 3
                controls = (x1 + step, y1 + tangents[i] * step, x2 - step, y2 - tangents[i+1] * step, x2, y2)
                area.cubicTo(*controls)
                segment = QPainterPath(QPointF(x1, y1))
                segment.cubicTo(*controls)
                charging = points[i+1][2]
                color = QColor("#60cf93") if charging else QColor(self.accent)
                if charging is None:
                    color.setAlphaF(.45)
                painter.setPen(QPen(color, 2, Qt.SolidLine, Qt.RoundCap))
                painter.drawPath(segment)
            area.lineTo(width + 46, height + 10)
            area.lineTo(46, height + 10)
            area.closeSubpath()
            gradient = QLinearGradient(0, 10, 0, height + 10)
            top = QColor(self.accent)
            top.setAlphaF(.15)
            gradient.setColorAt(0, top)
            gradient.setColorAt(1, Qt.transparent)
            painter.fillPath(area, gradient)
            painter.setPen(Qt.NoPen)
            painter.setBrush(self.accent)
            painter.drawEllipse(QPointF(*coords[-1]), 3, 3)
            painter.setPen(QColor("#9c9ca3"))
            for stamp, align in ((start, Qt.AlignLeft), (end, Qt.AlignRight)):
                label = datetime.fromtimestamp(stamp / 1000).strftime("%m/%d %H:%M")
                painter.drawText(46, self.height() - 40, width, 26, align | Qt.AlignVCenter, label)


class SongText(QLabel):
    def __init__(self, name):
        super().__init__(objectName=name)
        self.setSizePolicy(QSizePolicy.Ignored, QSizePolicy.Preferred)
        self.setTextFormat(Qt.PlainText)

    def set_line(self, text):
        self.setToolTip(text)
        self.setText(self.fontMetrics().elidedText(text, Qt.ElideRight, self.width()))

    def resizeEvent(self, event):
        super().resizeEvent(event)
        self.set_line(self.toolTip())


class SongLine(QWidget):
    def __init__(self, size):
        super().__init__()
        self.art = QLabel(alignment=Qt.AlignCenter)
        self.art.setFixedSize(size, size)
        self.art.setStyleSheet("background:#28282f;color:#d0cbc2;border-radius:7px;font-size:20px")
        self.title = SongText("songTitle")
        self.subtitle = SongText("foot")
        self.time = QLabel(objectName="gain")
        layout = QHBoxLayout(self)
        layout.setContentsMargins(0, 5, 0, 5)
        layout.setSpacing(13)
        layout.addWidget(self.art)
        text = QVBoxLayout()
        text.setSpacing(4)
        text.addWidget(self.title)
        text.addWidget(self.subtitle)
        layout.addLayout(text, 1)
        layout.addWidget(self.time)

    def populate(self, track, elapsed, covers, detail):
        path = covers.lookup(track)
        image = QPixmap(str(path)) if path else QPixmap()
        if image.isNull():
            self.art.setText("♫")
        else:
            size = self.art.width() * 2
            image = image.scaled(size, size, Qt.KeepAspectRatioByExpanding, Qt.SmoothTransformation)
            cropped = image.copy((image.width()-size)//2, (image.height()-size)//2, size, size)
            cropped.setDevicePixelRatio(2)
            self.art.setPixmap(cropped)
        self.title.set_line(track["title"])
        self.subtitle.set_line(detail)
        self.art.setToolTip(track["album"])
        self.time.setText("不足 1 秒" if 0 < elapsed < 1000 else f"{elapsed//60000}:{elapsed//1000%60:02d}")


class History:
    def __init__(self, window):
        self.w = window
        self.store = Store(Path(window.prefs.fileName()).with_name("history5.sqlite"))
        self.music = MusicLog(self.store.db)
        self.current = None
        self.link = None
        self.offset = None
        self.requested = False
        page = window.page("收听与电量")
        self.covers = Covers(Path(window.prefs.fileName()).parent / "covers")
        self.cover_timer = QTimer(window, interval=220)
        self.cover_timer.timeout.connect(lambda: self.covers.tick(self.w.peer.send))
        self.cover_timer.start()
        header = QHBoxLayout()
        self.w.shortcut_row(header, "‹  设备", 2)
        header.addWidget(QLabel("收听与电量", objectName="title"))
        header.addStretch()
        self.period = DropChoice()
        self.period.setFixedWidth(148)
        for name, days in (("今天", 1), ("近 7 天", 7), ("近 30 天", 30), ("近 180 天", 180)):
            self.period.addItem(name, days)
        self.period.setCurrentIndex(1)
        header.addWidget(self.period)
        page.addLayout(header)
        music, battery, usage = window.sections(page, ("听歌报告", "电量历史", "耳机使用"))
        self.copy_music = QPushButton("复制报告", objectName="more")
        self.copy_music.clicked.connect(self.copy_report)
        self.music_total = QLabel(objectName="title")
        self.music_sources = QLabel(objectName="note")
        self.music_sources.setTextFormat(Qt.PlainText)
        self.music_sources.setWordWrap(True)
        top = QHBoxLayout()
        top.addWidget(self.music_total)
        top.addStretch()
        top.addWidget(self.copy_music)
        music.addLayout(top)
        music.addWidget(self.music_sources)
        columns = QHBoxLayout()
        columns.setSpacing(16)
        left, right = QVBoxLayout(), QVBoxLayout()
        columns.addLayout(left, 11)
        columns.addLayout(right, 10)
        music.addLayout(columns)
        top_tracks = window.card(left, "常听歌曲")
        self.ranked = [SongLine(60) for _ in range(5)]
        for row in self.ranked:
            top_tracks.addWidget(row)
        self.artists_box = window.card(left, "常听歌手")
        self.artists = [SongText("artistLine") for _ in range(3)]
        for artist in self.artists:
            self.artists_box.addWidget(artist)
        self.recent_box = window.card(right, "最近听过")
        self.latest = [SongLine(44) for _ in range(10)]
        for row in self.latest:
            self.recent_box.addWidget(row)
        left.addStretch()
        right.addStretch()
        self.ranking_card = top_tracks.parentWidget()
        box = window.card(battery, "电量趋势")
        self.plot = BatteryPlot()
        box.addWidget(self.plot)
        box.addWidget(QLabel("绿色表示充电，浅线连接断连前后的读数。", objectName="note"))
        box = window.card(battery, "续航估算")
        self.analysis = QLabel()
        self.analysis.setWordWrap(True)
        self.analysis.setTextFormat(Qt.PlainText)
        box.addWidget(self.analysis)
        box = window.card(usage, "耳机确认的播放时长")
        self.total = QLabel(objectName="title")
        self.sources = QLabel()
        self.sources.setWordWrap(True)
        box.addWidget(self.total)
        box.addWidget(self.sources)
        self.recent_toggle = QPushButton("展开", objectName="more")
        self.recent_toggle.setCheckable(True)
        self.recent_toggle.toggled.connect(self.show_recent)
        self.recent_lines = []
        box = window.card(usage, "最近播放", self.recent_toggle)
        self.recent = QLabel()
        self.recent.setWordWrap(True)
        self.recent.setTextFormat(Qt.PlainText)
        box.addWidget(self.recent)
        self.period.currentIndexChanged.connect(lambda: self.recent_toggle.setChecked(False))
        window.address.currentTextChanged.connect(lambda: self.recent_toggle.setChecked(False))
        self.period.currentIndexChanged.connect(self.refresh)
        window.address.currentTextChanged.connect(self.refresh)
        self.timer = QTimer(window, interval=15000)
        self.timer.timeout.connect(self.checkpoint)
        self.timer.start()
        self.redraw = QTimer(window, interval=200, singleShot=True)
        self.redraw.timeout.connect(self.refresh)
        self.timer.timeout.connect(self.refresh)
        self.refresh()

    def copy_report(self):
        QApplication.clipboard().setText("听歌报告 · " + self.period.currentText() + "\n" + self.report)
        self.w.info.setText("已复制听歌报告")

    def show_music(self, start, end):
        plays = self.music.read(self.address())
        summary = music_summary(plays, start, end)
        tracks, sources, artists, songs, _, recent = summary
        headline, details, history = report_text(summary, duration)
        self.report = "\n".join((headline, details, history))
        self.music_total.setText(headline)
        self.music_sources.setText("       ".join(f"{name}    {duration(t)}" for name, t in sources.items()) or details)
        self.copy_music.setEnabled(bool(songs))
        self.ranking_card.setVisible(bool(songs))
        self.recent_box.parentWidget().setVisible(bool(recent))
        self.artists_box.parentWidget().setVisible(bool(artists))
        ordered = sorted(songs, key=songs.get, reverse=True)
        for i, row in enumerate(self.ranked):
            row.setVisible(i < len(ordered))
            if i < len(ordered):
                track = tracks[ordered[i]]
                row.populate(track, songs[ordered[i]], self.covers, track["artist"] or track["album"])
        for i, row in enumerate(self.latest):
            row.setVisible(i < len(recent))
            if i < len(recent):
                item = recent[i]
                stamp = datetime.fromtimestamp(item["start"]/1000).strftime("%m/%d %H:%M")
                row.populate(item["track"], item["time"], self.covers, stamp + "   ·   " + item["key"][1])
        for i, line in enumerate(self.artists):
            line.setVisible(i < len(artists))
            if i < len(artists):
                name = sorted(artists, key=artists.get, reverse=True)[i]
                line.set_line(name + "    ·    " + duration(artists[name]))
        if self.covers.address == self.address():
            self.covers.enqueue(sorted(plays, key=lambda p: p["end"], reverse=True))

    def address(self):
        return self.w.address.currentText().strip().upper()

    def request_sync(self):
        self.link = None
        self.sent_at = now_ms()
        self.music.link = None
        try:
            pc_name = socket.gethostname()
        except OSError:
            pc_name = ""
        self.requested = self.w.peer.send("historyOpen5", music=True, pcName=pc_name)

    def network(self, op, msg):
        if op == "thumbnail":
            if self.covers.save(*msg):
                self.redraw.start()
        elif op in ("coverNeed", "coverData"):
            if self.covers.receive(msg, self.w.peer.send):
                self.redraw.start()
        elif op in ("ready","offline","mismatch"):
            self.link = None
            self.music.link = None
            self.covers.link(None)
            self.requested = False
        elif op == "mediaState" and not self.requested:
            self.request_sync()
        elif op == "historyReady5" and self.requested and msg.get("address") == self.address():
            clock = msg.get("clock")
            if type(clock) is not int:
                return
            offset = clock - (now_ms()+self.sent_at)//2
            if abs(offset)>86400000:
                self.w.info.setText("两端系统时间相差超过一天，已暂停历史同步")
                return
            self.offset = offset
            self.link = self.address()
            self.music.connect(self.link, offset, self.w.peer.send)
            self.covers.link(self.link)
            self.redraw.start()
            rows = [r for r in self.store.read(self.link) if r["origin"] == "PC"]
            pending = [r for r in rows if "offsetMs" not in r]
            for row in pending:
                row["offsetMs"] = self.offset
            if pending:
                self.store.save(self.link,pending)
                self.redraw.start()
            for offset in range(0,len(rows),20):
                if not self.w.peer.send("history5",address=self.link,rows=rows[offset:offset+20]):
                    break
        elif op == "music5" and self.link and self.link == msg.get("address") == self.address():
            rows = msg.get("rows")
            if isinstance(rows, list) and 0 < len(rows) <= 4:
                plays = [phone_play(row) for row in rows]
                if all(plays):
                    self.music.save(self.link, plays)
                    self.redraw.start()
        elif op == "history5" and self.link and self.link == msg.get("address") == self.address():
            rows = msg.get("rows")
            if isinstance(rows,list) and 0 < len(rows) <= 20 and all(map(phone_row,rows)):
                self.store.save(self.link,rows)
                self.redraw.start()
            else:
                self.w.info.setText("已拒绝格式错误的历史记录")
        elif op == "localAudio":
            active = (self.w.controls.shared or {}).get("active")
            track = msg.get("track") if active not in ("PHONE", "UNKNOWN") else None
            if self.music.sample(self.address(), track, now_ms()):
                self.redraw.start()
            if not self.current or not msg["playing"]:
                return
            # The headset can report PLAY before the system media session updates.
            values = self.current[1]
            if values["playing"] and values["source"] == "UNKNOWN":
                values.update(source="PC", volume=msg["volume"])
        elif op == "observation":
            self.observe(*msg)

    def observe(self, stamp, address, values):
        if values is not None:
            source = ""
            local = self.w.controls.local
            if values["playing"]:
                active = (self.w.controls.shared or {}).get("active")
                source = active if active in ("PHONE","PC") else "PC" if local.get("playing") else "UNKNOWN"
            values.update(source=source,volume=local.get("volume",-1) if source=="PC" else -1)
        if self.current and self.current[0] == address and values is not None and all(
                self.current[1][k] == v for k,v in values.items()):
            return
        self.checkpoint(stamp)
        self.current = None if values is None else (address,values,stamp,"a5_pc_"+uuid.uuid4().hex)

    def checkpoint(self, stamp=None):
        if not self.current:
            return
        address,values,start,key = self.current
        stop = stamp if stamp is not None else now_ms()
        if stop <= start:
            return
        if "offsetMs" not in values and self.offset is not None:
            values["offsetMs"] = self.offset
        row = dict(values,id=key,origin="PC",start=start,end=stop)
        self.store.save(address,[row])
        if self.link == address:
            self.w.peer.send("history5",address=address,rows=[row])
        self.redraw.start()

    def close(self):
        self.timer.stop()
        self.cover_timer.stop()
        self.checkpoint()
        self.redraw.stop()
        self.music.sample(None, None, now_ms())
        self.store.db.close()

    def remaining_hours(self, level):
        rate, _, _ = discharge_metrics(self.plot.rows)
        return level / rate if rate else None

    def show_recent(self):
        expanded = self.recent_toggle.isChecked()
        self.recent_toggle.setVisible(len(self.recent_lines) > 3)
        self.recent_toggle.setText("收起" if expanded else "展开")
        visible = self.recent_lines if expanded else self.recent_lines[:3]
        self.recent.setText("\n".join(visible) or "暂无记录")

    def refresh(self):
        now = datetime.now()+timedelta(milliseconds=self.offset or 0)
        begin = now.replace(hour=0,minute=0,second=0,microsecond=0)-timedelta(days=self.period.currentData()-1)
        start = int(begin.timestamp()*1000)
        end = int(now.timestamp()*1000)
        rows = [dict(r,start=max(start,r["start"]),end=min(end,r["end"]))
                for r in merged(self.store.read(self.address())) if r["end"]>start and r["start"]<end]
        self.show_music(start, end)
        self.plot.rows = rows
        self.plot.points = battery_points(rows)
        self.plot.update()
        names = {"PC":"电脑","PHONE":"手机","OTHER":"其他设备","UNKNOWN":"未知来源"}
        times = defaultdict(int)
        recent = []
        for r in rows:
            if r["playing"]:
                source = names.get(r["source"],"未知来源")
                times[source] += r["end"]-r["start"]
                if recent and recent[-1]["source"] == source and 0 <= r["start"] - recent[-1]["end"] <= 60_000:
                    recent[-1]["end"] = r["end"]
                    recent[-1]["played"] += r["end"] - r["start"]
                else:
                    recent.append(dict(start=r["start"], end=r["end"], source=source, played=r["end"] - r["start"]))
        self.total.setText(duration(sum(times.values())))
        self.sources.setText("   ·   ".join(f"{k} {duration(v)}" for k,v in times.items()) or "暂无耳机播放报告")
        self.recent_lines = []
        for visit in reversed(recent[-10:]):
            stamp = datetime.fromtimestamp(visit["start"] / 1000).strftime("%m/%d %H:%M")
            self.recent_lines.append(f"{stamp}   {visit['source']}   {duration(visit['played'])}")
        self.show_recent()
        detail = power_summary(rows)
        if self.period.currentData()==180:
            for n in range(6):
                date = begin+timedelta(days=30*n)
                low = int(date.timestamp()*1000)
                high = int((date+timedelta(days=30)).timestamp()*1000)
                period = [r for r in rows if low <= r["start"] and r["end"] <= high]
                if period:
                    detail += "\n"+date.strftime("%m/%d 起 30 天    ")+power_summary(period).splitlines()[0]
        self.analysis.setText(detail.replace("\n", "\n\n"))


def discharge_metrics(rows):
    observed = drop = 0
    modes = defaultdict(lambda: [0,0])
    mode_names = {"AMBIENT_SOUND":"环境声", "NOISE_CANCELING":"降噪", "OFF":"关闭"}
    mixed = False
    segment = 0
    last = None
    for i,r in enumerate(rows):
        level = r["battery"]
        if level is None or r["charging"] is not False:
            mixed = False
            segment = 0
            continue
        last = level
        following = rows[i+1] if i+1<len(rows) and rows[i+1]["start"] == r["end"] else None
        if following and (following["charging"] is not False or following["battery"] is None
                          or following["battery"]>level):
            segment = 0
            mixed = False
            continue
        elapsed = r["end"]-r["start"]
        change = level-following["battery"] if following else 0
        observed += elapsed
        drop += change
        segment += elapsed
        if following and any(r[k]!=following[k] for k in ("mode","level","codec")):
            mixed = True
        if change or not following:
            if not mixed and r["mode"] in mode_names and r["codec"]!="UNKNOWN":
                mode = mode_names[r["mode"]]
                if r["mode"]=="AMBIENT_SOUND":
                    mode += str(r["level"])
                bucket = modes[mode+" · "+r["codec"]]
                bucket[0] += segment
                bucket[1] += change
            mixed = False
            segment = 0
    rate = drop * 3600000 / observed if observed >= 1800000 and drop >= 3 else None
    return rate, last, modes


def power_summary(rows):
    rate, last, modes = discharge_metrics(rows)
    if rate is None:
        return "放电样本不足，暂不估算续航"
    parts = [f"每小时平均耗电 {rate:.1f}%"]
    if rows and rows[-1]["charging"] is False and rows[-1]["battery"] is not None:
        parts.append(f"按末次读数 {last}% 估算还可使用 {last/rate:.1f} 小时")
    for name,(elapsed,change) in sorted(modes.items()):
        if elapsed>=1800000 and change>=3:
            parts.append(f"{name}   {change*3600000/elapsed:.1f}% / 小时")
    return "\n".join(parts)
