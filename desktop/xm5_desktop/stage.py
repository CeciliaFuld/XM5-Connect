"""Local GLB viewer and telemetry widgets for the desktop controls."""
import ctypes
import json
from pathlib import Path
import struct
import sys
from tempfile import TemporaryDirectory

from PySide6.QtCore import Qt, QTimer, QUrl
from PySide6.QtGui import QColor, QPainter, QPen, QPixmap, QPainterPath, QLinearGradient
from PySide6.QtWidgets import QSizePolicy, QApplication, QLabel, QStackedLayout, QWidget

BASE = Path(getattr(sys, "_MEIPASS", Path(__file__).resolve().parents[1]))
ASSETS = (BASE if hasattr(sys, "_MEIPASS") else BASE.parent) / "design" / "assets"
PALETTES = json.loads((ASSETS / "colorways.json").read_text("utf8"))["colorways"]


def colored_model(destination, palette, connected, nc, *, ring=False):
    # Patch just the material JSON. Preserve the original BIN, UVs and normal maps.
    raw = (ASSETS / ("nc-ring.glb" if ring else "wh1000xm5.glb")).read_bytes()
    end = 20 + struct.unpack_from("<I", raw, 12)[0]
    doc = json.loads(raw[20:end])
    dark = palette in (PALETTES["BLACK"], PALETTES["MIDNIGHT_BLUE"])
    for material in doc["materials"]:
        name = material.get("name")
        if ring:
            tint = QColor(palette["accent"]).getRgbF()[:3]
            material["pbrMetallicRoughness"]["baseColorFactor"] = [*(c ** 2.2 for c in tint), .6]
            continue
        # Keep the original decal alpha. Raise just the ink on dark finishes, as in the prototype.
        if connected and dark and name in ("Material.002", "Material.003", "Material.004",
                                           "Material.005", "Material.006", "Material.007"):
            if name == "Material.003":
                material["emissiveFactor"] = [.42, .07, .012]
            else:
                strength = .095 if name == "Material.007" else .29
                material["emissiveFactor"] = [strength] * 3
        factors = palette["materials"].get(name)
        if not factors:
            continue
        rgb = factors[:3]
        if not connected:
            rgb = [sum(rgb) / 3 * .85 + value * .15 for value in rgb]
        elif nc and "plastic" in name.lower():
            rgb = [value * .92 for value in rgb]
        material["pbrMetallicRoughness"]["baseColorFactor"] = [*rgb, 1]
    chunk = json.dumps(doc, separators=(",", ":")).encode()
    chunk += b" " * (-len(chunk) % 4)
    header = struct.pack("<4s4I", b"glTF", 2, 20 + len(chunk) + len(raw) - end,
                         len(chunk), 0x4E4F534A)
    destination.write_bytes(header + chunk + raw[end:])


def battery_saver():
    status = (ctypes.c_ubyte * 12)()
    return bool(ctypes.windll.kernel32.GetSystemPowerStatus(status) and status[3] == 1)


class Stage(QWidget):
    def __init__(self, prefs):
        super().__init__()
        self.prefs = prefs
        self.cache = TemporaryDirectory(prefix="xm5-")
        self.viewer = None
        self.loading = False
        self.failed = QApplication.platformName() == "offscreen"
        self.page = 3
        self.online = False
        self.mode = "off"
        self.active = False
        self.current = None
        self.last_snapshot = None
        self.stack = QStackedLayout(self)
        self.snapshot = QLabel(alignment=Qt.AlignCenter)
        self.snapshot.setSizePolicy(QSizePolicy.Ignored, QSizePolicy.Ignored)
        self.stack.addWidget(self.snapshot)
        self.poll = QTimer(self, interval=5000)
        self.poll.timeout.connect(self.sync)

    def load(self):
        from PySide6 import QtQuick3D
        from PySide6.QtQuickWidgets import QQuickWidget
        viewer = QQuickWidget(self)
        viewer.setResizeMode(QQuickWidget.SizeRootObjectToView)
        viewer.sceneGraphError.connect(self.fallback)
        viewer.setClearColor(QColor("#0B0B0D"))
        viewer.setSource(QUrl.fromLocalFile(str(Path(__file__).with_name("Stage.qml"))))
        if not viewer.rootObject():
            self.fallback()
            return
        self.viewer = viewer
        self.stack.addWidget(viewer)
        viewer.rootObject().unavailable.connect(self.fallback)

    def fallback(self, *_):
        self.failed = True
        QTimer.singleShot(0, self.sync)

    def set_active(self, active):
        self.active = active
        if active:
            self.poll.start()
            self.sync()
        else:
            self.poll.stop()
            if self.viewer and self.viewer.rootObject() is not None:
                self.viewer.rootObject().setProperty("active", False)

    def set_page(self, index):
        self.page = index
        self.sync()

    def sync(self):
        if self.loading or not self.active:
            return
        color = self.prefs.value("ui/colorway", "BLACK")
        live = self.prefs.value("ui/live", True, type=bool) and not battery_saver()
        if live and not self.failed and self.viewer is None:
            try:
                # Creating the native scene graph can re-enter Window.showEvent.
                self.loading = True
                self.load()
            except (ImportError, RuntimeError):
                self.failed = True
            finally:
                self.loading = False
        if self.failed or not live:
            if self.viewer and self.viewer.rootObject() is not None:
                self.viewer.rootObject().setProperty("active", False)
            if self.stack.currentWidget() != self.snapshot:
                self.stack.setCurrentWidget(self.snapshot)
            self.update_snapshot()
            return
        self.stack.setCurrentWidget(self.viewer)
        root = self.viewer.rootObject()
        if root is None:
            self.fallback()
            return
        root.setProperty("active", True)
        root.setProperty("page", self.page)
        root.setProperty("online", self.online)
        root.setProperty("mode", self.mode)
        root.setProperty("accent", QColor(PALETTES[color]["accent"]))
        key = (color, self.online, self.mode == "nc")
        if self.current != key or root.property("asset").isEmpty():
            model = Path(self.cache.name) / f"{color}-{int(self.online)}-{int(key[2])}.glb"
            try:
                if self.online and key[2]:
                    ring = Path(self.cache.name) / f"{color}-ring.glb"
                    if not ring.exists():
                        colored_model(ring, PALETTES[color], True, True, ring=True)
                    root.setProperty("ringAsset", QUrl.fromLocalFile(str(ring)))
                if not model.exists():
                    colored_model(model, PALETTES[color], self.online, key[2])
            except OSError:
                self.fallback()
                return
            self.current = key
            root.setProperty("asset", QUrl.fromLocalFile(str(model)))

    def update_snapshot(self):
        color = self.prefs.value("ui/colorway", "BLACK")
        key = color, self.online, self.size()
        if key == self.last_snapshot:
            return
        self.last_snapshot = key
        pic = QPixmap(str(ASSETS / f"{color}.webp"))
        if not self.online:
            image = pic.toImage()
            alpha = image.convertToFormat(image.Format.Format_Alpha8)
            gray = image.convertToFormat(image.Format.Format_Grayscale8).convertToFormat(image.Format.Format_ARGB32)
            gray.setAlphaChannel(alpha)
            pic = QPixmap.fromImage(gray)
        scaled = pic.scaled(self.size(), Qt.KeepAspectRatio, Qt.SmoothTransformation)
        if not scaled.isNull():
            pix = QPixmap(scaled.size())
            pix.fill(Qt.transparent)
            with QPainter(pix) as painter:
                painter.setOpacity(1 if self.online else .45)
                painter.drawPixmap(0, 0, scaled)
            self.snapshot.setPixmap(pix)
            self.snapshot.setMinimumSize(0, 0)

    def resizeEvent(self, event):
        super().resizeEvent(event)
        if self.stack.currentWidget() == self.snapshot:
            self.update_snapshot()


class Meter(QWidget):
    def __init__(self, bands=None):
        super().__init__()
        self.bands = bands
        self.level = None
        self.accent = QColor("#E8E2D6")
        if bands:
            self.setFixedHeight(66)
        else:
            self.setFixedSize(120, 120)
        for slider in bands or []:
            slider.valueChanged.connect(self.update_curve)

    def update_curve(self, _):
        self.update()

    def paintEvent(self, event):
        with QPainter(self) as painter:
            painter.setRenderHint(QPainter.Antialiasing)
            if self.bands:
                path = QPainterPath()
                step = self.width() / 5
                midline = self.height() / 2
                for i, slider in enumerate(self.bands):
                    x, y = step * (i + .5), midline - slider.value() / 10 * midline * .84
                    if i:
                        mid = x - step / 2
                        path.cubicTo(mid, path.currentPosition().y(), mid, y, x, y)
                    else:
                        path.moveTo(0, y)
                        path.lineTo(x, y)
                path.lineTo(self.width(), y)
                painter.setPen(QColor("#252528"))
                painter.drawLine(0, int(midline), self.width(), int(midline))
                area = QPainterPath(path)
                area.lineTo(self.width(), self.height())
                area.lineTo(0, self.height())
                gradient = QLinearGradient(0, path.boundingRect().top(), 0, self.height())
                fill = QColor(self.accent)
                fill.setAlphaF(.22)
                gradient.setColorAt(0, fill)
                fill.setAlpha(0)
                gradient.setColorAt(1, fill)
                painter.fillPath(area, gradient)
                painter.setPen(QPen(self.accent, 2))
                painter.drawPath(path)
                return
            painter.translate(60, 60)
            painter.setPen(QPen(QColor("#222227"), 6))
            painter.drawEllipse(-52, -52, 104, 104)
            if self.level is not None:
                color = QColor("#ff6b5e") if self.level <= 20 else self.accent
                painter.setPen(QPen(color, 6, Qt.SolidLine, Qt.RoundCap))
                painter.drawArc(-52, -52, 104, 104, 90 * 16, round(-57.6 * self.level))
