"""Native Windows UI for the WH-1000XM5. No LAN listener or demo connection."""

from concurrent.futures import ThreadPoolExecutor
import ctypes
import uuid
import re
import sys
import sqlite3
import winreg
from pathlib import Path
import time
import qrcode
from PySide6.QtNetwork import QNetworkInterface
from . import __version__
from .history import History
from .profile import prepare_profile
from .eq_library import EqLibrary
from .studio import Chips, DropChoice, FieldChoice, NavigationButton, Swatch, Toggle, theme
from .stage import BASE, PALETTES, Stage, Meter
from .media_scenes import DesktopControls
from .companion import state_signature, Companion, decode_packet, local_ip, query_for

from PySide6.QtCore import Qt, QRect, QSettings, QTimer, Signal, QLockFile, QStandardPaths
from PySide6.QtGui import QActionGroup, QColor, QCursor, QIcon, QPainter, QPixmap
from PySide6.QtWidgets import (
    QApplication, QBoxLayout, QSizePolicy, QButtonGroup, QFrame, QGridLayout,
    QHBoxLayout, QInputDialog, QLabel, QMainWindow, QMenu, QMessageBox, QPushButton,
    QScrollArea, QSlider, QStackedWidget, QSystemTrayIcon, QVBoxLayout, QWidget,
)

from .bt_client import WindowsRfcommBackend
from .hotkeys import GlobalHotkeyManager
from .settings import QUERIES, setting_command
from .v2_protocol import AmbientSoundMode, EqPreset, V2Command, Xm5V2Protocol as Sony

SHORTCUTS = [
    ("Ctrl+Alt+N", "nc", "降噪"),
    ("Ctrl+Alt+Shift+A", "amb", "环境声"),
    ("Ctrl+Alt+Shift+O", "off", "关闭环境声控制"),
    ("Ctrl+Alt+H", "handoff", "连接或释放耳机设置服务"),
]
MODES = dict(zip(("nc", "amb", "off"), AmbientSoundMode))
MODE_LABELS = {"nc": "降噪", "amb": "环境声", "off": "关闭"}
PRESET_NAMES = ["关闭", "欢快", "激昂", "醇美", "放松", "原声", "高音增强",
                "低音增强", "演说", "手动", "自定义 1", "自定义 2"]
QUICK = {0: "无", 1: "Spotify Tap", 2: "Endel", 7: "QQ 音乐"}
POWER = {16: "摘下约 15 分钟后关机", 17: "不自动关机"}


def gain_label(value):
    if value is None:
        return "—"
    return f"{value:+d}" if value else "0"


def icon():
    return QIcon(str(BASE / "xm5.ico"))


def paired_headphones():
    path = r"SYSTEM\CurrentControlSet\Services\BTHPORT\Parameters\Devices"
    with winreg.OpenKey(winreg.HKEY_LOCAL_MACHINE, path) as root:
        for i in range(winreg.QueryInfoKey(root)[0]):
            mac = winreg.EnumKey(root, i)
            with winreg.OpenKey(root, mac) as device:
                try:
                    name, _ = winreg.QueryValueEx(device, "Name")
                except FileNotFoundError:
                    continue
                if isinstance(name, bytes):
                    name = name.rstrip(b"\0").decode("utf-8", errors="replace")
                if name.upper() == "WH-1000XM5":
                    yield ":".join(mac[j:j+2] for j in range(0, 12, 2)).upper()


class TrayMenu(QMenu):
    """Keep the popup clear of the tray icon, including in the overflow flyout."""

    def showEvent(self, event):
        super().showEvent(event)
        cursor = QCursor.pos()
        screen = QApplication.screenAt(cursor)
        if not screen:
            return
        bounds = screen.availableGeometry()
        icon = self.parent().tray.geometry()
        if not icon.contains(cursor):
            # Windows can report the taskbar chevron instead of the hidden icon.
            icon = QRect(0, 0, 36, 36)
            icon.moveCenter(cursor)
        gap = 6
        above = icon.top() - gap - self.height()
        below = icon.bottom() + gap + 1
        if above >= bounds.top() or below + self.height() <= bounds.bottom() + 1:
            x = icon.center().x() - self.width() // 2
            y = above if above >= bounds.top() else below
        else:
            x = icon.right() + gap if icon.center().x() < bounds.center().x() else icon.left() - gap - self.width()
            y = icon.center().y() - self.height() // 2
        self.move(max(bounds.left(), min(x, bounds.right() - self.width() + 1)),
                  max(bounds.top(), min(y, bounds.bottom() - self.height() + 1)))


class Window(QMainWindow):
    completed = Signal(object)
    probed = Signal(object)
    shortcut = Signal(str)
    incoming = Signal(str, object)
    remote_done = Signal(object)
    move_done = Signal(object)

    def __init__(self, backend, prefs, addresses):
        super().__init__()
        self.local = self.bt = backend
        self.pc_owner = False
        self.shared = {}
        self.check_at = 0.0
        self.checked_at = 0.0
        self.health_ws = None
        self.check_number = 0
        self.waiting_takeover = False
        self.moving = False
        self.mismatch = False
        self.probing = False
        self.probe_after = {}
        self.refresh_queue = []
        self.discovery = set()
        self.deferred = set()
        self.probe_failures = 0
        self.next_probe = 0.0
        self.phone_loading_until = 0.0
        self.retry_at = 0.0
        self.reconnect_address = None
        self.reconnecting = False
        self.quality_started = -45.0
        self.retry_count = 0
        self.last_control_loss = None
        self.short_loss_at = None
        self.yielded_address = None
        self.output_missing_since = None
        self.pending_mode = None
        self.command_source = None
        self.phone_codec = None
        self.last_phone_codec = None
        self.peer = Companion(prefs, self.incoming.emit)
        self.incoming.connect(self.network_event)
        self.remote_done.connect(self.remote_result)
        self.move_done.connect(self.after_move)
        self.prefs = prefs
        self.pool = ThreadPoolExecutor(max_workers=1)
        self.connecting = False
        self.busy = False
        self.online = False
        self.ending = False
        self.last = {}
        self.fields = {}
        self.setWindowTitle("XM5 Connect")
        self.setWindowIcon(icon())
        self.resize(1200, 760)
        self.setMinimumSize(960, 620)
        self.color = prefs.value("ui/colorway", "BLACK")
        if self.color not in PALETTES:
            self.color = "BLACK"
            prefs.setValue("ui/colorway", self.color)
        self.accent = QColor(PALETTES[self.color]["accent"])
        self.setStyleSheet(theme(self.accent.name()))
        root = QWidget()
        self.setCentralWidget(root)
        layout = QHBoxLayout(root)
        layout.setContentsMargins(0, 0, 0, 0)
        layout.setSpacing(0)
        panel = QFrame(objectName="sidebar")
        self.sidebar = panel
        panel.setFixedWidth(200)
        side = QVBoxLayout(panel)
        side.setContentsMargins(10, 20, 10, 24)
        side.setSpacing(2)
        brand = QLabel("WH-1000XM5", objectName="brand")
        brand.setContentsMargins(12, 0, 0, 4)
        side.addWidget(brand)
        self.status = QLabel(objectName="note")
        self.status.setContentsMargins(12, 0, 0, 18)
        side.addWidget(self.status)
        self.pages = QStackedWidget()
        self.nav = QButtonGroup(self)
        self.nav.idClicked.connect(self.pages.setCurrentIndex)
        self.titles = ("声音", "均衡器", "设备", "连接", "偏好", "同步", "媒体与播报", "自动场景", "收听与电量")
        self.subtitles = ("环境声音控制", "音质与 Clear Bass", "电池与系统信息", "蓝牙与多点连接",
                          "外观与快捷键", "与手机局域网同步", "音量与手机通知", "场景与自动化", "播放时长与电量历史")
        self.parent_pages = {6: 3, 7: 0, 8: 2}
        for index, symbol in enumerate(("sound", "eq", "device", "bluetooth", "settings", "sync")):
            button = NavigationButton(symbol, self.titles[index])
            self.nav.addButton(button, index)
            side.addWidget(button)
        side.addStretch()
        self.info = QLabel(objectName="note")
        self.info.setWordWrap(True)
        self.info.setTextFormat(Qt.PlainText)
        self.info.setContentsMargins(12, 0, 10, 15)
        side.addWidget(self.info)
        self.version = QLabel(objectName="foot")
        self.version.setContentsMargins(12, 0, 0, 0)
        side.addWidget(self.version)
        layout.addWidget(panel)

        self.columns = QBoxLayout(QBoxLayout.LeftToRight)
        layout.addLayout(self.columns, 1)
        self.center = QWidget()
        visual = QVBoxLayout(self.center)
        visual.setContentsMargins(0, 0, 0, 0)
        visual.setSpacing(0)
        self.header = QWidget()
        self.header.setFixedHeight(80)
        header = QVBoxLayout(self.header)
        header.setContentsMargins(30, 23, 10, 0)
        header.setSpacing(1)
        self.heading = QLabel(objectName="title")
        self.description = QLabel(objectName="note")
        header.addWidget(self.heading)
        header.addWidget(self.description)
        visual.addWidget(self.header)
        self.stage = Stage(prefs)
        self.stage.setSizePolicy(QSizePolicy.Ignored, QSizePolicy.Ignored)
        visual.addWidget(self.stage, 1)
        self.footer = QWidget()
        self.footer.setFixedHeight(90)
        footer = QVBoxLayout(self.footer)
        footer.setContentsMargins(0, 0, 0, 15)
        footer.setSpacing(6)
        footer.addStretch()
        self.dots = QWidget()
        dots = QHBoxLayout(self.dots)
        dots.setContentsMargins(0, 0, 0, 0)
        dots.setSpacing(9)
        self.swatches = {}
        for key, item in PALETTES.items():
            dot = Swatch(item)
            dot.clicked.connect(lambda _, k=key: self.select_finish(k))
            self.swatches[key] = dot
            dots.addWidget(dot)
        footer.addWidget(self.dots, alignment=Qt.AlignHCenter)
        state_line = QHBoxLayout()
        state_line.setSpacing(6)
        self.led = QLabel()
        self.led.setFixedSize(6, 6)
        self.stage_status = QPushButton(objectName="status")
        self.stage_status.clicked.connect(self.open_connection)
        self.stage_status.setFixedHeight(24)
        state_line.addStretch()
        state_line.addWidget(self.led)
        state_line.addWidget(self.stage_status)
        state_line.addStretch()
        footer.addLayout(state_line)
        visual.addWidget(self.footer)
        self.columns.addWidget(self.center, 1)

        self.right = QFrame(objectName="settings")
        body = QVBoxLayout(self.right)
        body.setContentsMargins(1, 0, 0, 0)
        body.setSpacing(0)
        self.columns.addWidget(self.right)
        body.addWidget(self.pages, 1)
        self.sound_page()
        self.eq_page()
        self.device_page()
        self.connection_page(addresses)
        self.preferences_page()
        self.sync_page()
        self.controls = DesktopControls(self)
        self.history = History(self)
        self.local.observation = self.incoming.emit
        self.create_tray()
        self.shortcut.connect(self.run_shortcut)
        self.completed.connect(self.finish)
        self.probed.connect(self.probe_finished)
        self.monitor = QTimer(self, interval=500)
        if self.prefs.value("resumeDirect", False, type=bool):
            self.reconnect_address = self.address.currentText().strip().upper() or None
            self.retry_at = time.monotonic() + 3
        self.monitor.timeout.connect(self.maintain_connection)
        self.monitor.start()
        self.keys = GlobalHotkeyManager(self, dispatch=self.shortcut.emit, specs=SHORTCUTS)
        self.pages.currentChanged.connect(self.navigate)
        for label in self.pages.findChildren(QLabel, "note"):
            label.setWordWrap(True)
        self.select_finish(self.color)
        self.navigate(0)
        self.timer = QTimer(self, interval=300)
        self.timer.timeout.connect(self.refresh)
        self.timer.start()
        self.refresh(force=True)
        self.info.setText("")

    def navigate(self, index):
        main = self.parent_pages.get(index, index)
        self.nav.button(main).setChecked(True)
        self.heading.setText(self.titles[index])
        self.description.setText(self.subtitles[index])
        self.center.setVisible(index != 8)
        self.size_report(index == 8)
        self.stage.set_page(index)
        self.stage.set_active(index != 8 and self.isVisible() and not self.isMinimized())
        if index == 8:
            self.history.refresh()

    def size_report(self, report):
        if report:
            self.right.setMinimumWidth(0)
            self.right.setMaximumWidth(16777215)
        else:
            self.right.setFixedWidth(max(380, min(448, self.width() // 3)))

    def select_finish(self, key):
        self.color = key
        self.prefs.setValue("ui/colorway", key)
        accent = PALETTES[key]["accent"]
        self.accent = QColor(accent)
        self.setStyleSheet(theme(accent))
        for name, dot in self.swatches.items():
            dot.setChecked(name == key)
            dot.update()
        self.finish_picker.select(key)
        for meter in (self.battery_meter, self.curve, self.history.plot):
            meter.accent = self.accent
            meter.update()
        self.stage.sync()

    def toggle_stage(self, enabled):
        self.prefs.setValue("ui/live", enabled)
        self.stage.sync()

    def resizeEvent(self, event):
        super().resizeEvent(event)
        if not hasattr(self, "curve"):
            return
        compact = self.height() < 715
        self.sidebar.setFixedWidth(165 if self.width() < 1080 else 200)
        self.size_report(self.pages.currentIndex() == 8)
        self.header.setFixedHeight(64 if compact else 80)
        self.header.layout().setContentsMargins(26, 12 if compact else 22, 10, 0)
        self.footer.setFixedHeight(82 if compact else 94)
        self.curve.setFixedHeight(48 if compact else 70)
        for band in self.bands[:5]:
            band.setFixedHeight(94 if compact else 120)
        for paper in self.pages.findChildren(QWidget, "paper"):
            margin = 14 if compact else 20
            paper.layout().setContentsMargins(margin, margin, margin, margin)
            paper.layout().setSpacing(9 if compact else 12)
        for card in self.pages.findChildren(QFrame, "card"):
            pad = 13 if compact else 17
            card.layout().setContentsMargins(16, pad, 16, pad)
            card.layout().setSpacing(6 if compact else 9)
        for button in self.mode_buttons.values():
            button.setFixedHeight(34 if compact else 39)
        self.shortcut_card.setVisible(not (compact and self.ambient_options.isVisibleTo(self.pages.widget(0))
                                            and not self.conversation.isHidden()))

    def showEvent(self, event):
        super().showEvent(event)
        if QApplication.platformName() == "windows":
            # Keep the native frame and Windows snap behavior, including on a light desktop.
            dark = ctypes.c_int(1)
            ctypes.windll.dwmapi.DwmSetWindowAttribute(
                ctypes.c_void_p(int(self.winId())), 20, ctypes.byref(dark), ctypes.sizeof(dark)
            )
        self.stage.set_active(self.pages.currentIndex() != 8 and not self.isMinimized())

    def hideEvent(self, event):
        self.stage.set_active(False)
        super().hideEvent(event)

    def changeEvent(self, event):
        super().changeEvent(event)
        if event.type() == event.Type.WindowStateChange and hasattr(self, "stage"):
            self.stage.set_active(self.pages.currentIndex() != 8 and self.isVisible() and not self.isMinimized())

    def page(self, title):
        scroll = QScrollArea()
        scroll.setWidgetResizable(True)
        scroll.setFrameShape(QFrame.NoFrame)
        paper = QWidget(objectName="paper")
        scroll.setWidget(paper)
        box = QVBoxLayout(paper)
        box.setContentsMargins(19, 22, 19, 22)
        box.setSpacing(12)
        box.setAlignment(Qt.AlignTop)
        index = self.pages.addWidget(scroll)
        if index in self.parent_pages and index != 8:
            parent = self.parent_pages[index]
            self.shortcut_row(box, "‹   " + self.titles[parent], parent)
        return box

    def sections(self, page, names):
        """Switch groups in-place, without moving the stage or the left navigation."""
        header = QFrame(objectName="segments")
        bar = QHBoxLayout(header)
        bar.setContentsMargins(4, 4, 4, 4)
        bar.setSpacing(2)
        buttons = QButtonGroup(header)
        page.addWidget(header)
        panels = []
        for index, name in enumerate(names):
            button = QPushButton(name, objectName="segment", checkable=True)
            button.setFixedHeight(34)
            button.setSizePolicy(QSizePolicy.Ignored, QSizePolicy.Fixed)
            button.setChecked(index == 0)
            buttons.addButton(button, index)
            bar.addWidget(button, 1)
            panel = QWidget()
            group = QVBoxLayout(panel)
            group.setContentsMargins(0, 0, 0, 0)
            group.setSpacing(12)
            page.addWidget(panel)
            panel.setVisible(index == 0)
            panels.append(group)
        def switch(selected):
            for index, group in enumerate(panels):
                group.parentWidget().setVisible(index == selected)
        buttons.idClicked.connect(switch)
        return panels

    def shortcut_row(self, box, label, index):
        button = QPushButton(label, objectName="row")
        button.clicked.connect(lambda: self.pages.setCurrentIndex(index))
        box.addWidget(button)

    def card(self, page, title, trailing=None):
        card = QFrame(objectName="card")
        page.addWidget(card)
        box = QVBoxLayout(card)
        box.setSpacing(9)
        box.setContentsMargins(16, 17, 16, 17)
        if title:
            row = QHBoxLayout()
            row.addWidget(QLabel(title, objectName="section"), 1)
            if trailing is not None:
                row.addWidget(trailing)
            box.addLayout(row)
        return box

    @staticmethod
    def row(box, label, value, divider=False):
        if divider:
            box.addWidget(QFrame(objectName="divider"))
        row = QHBoxLayout()
        left = QLabel(label)
        left.setWordWrap(True)
        row.addWidget(left, 1)
        row.addWidget(value)
        box.addLayout(row)

    def field(self, box, key, label, options, position=0, divider=False):
        choice = FieldChoice(objectName="field")
        choice.setFixedWidth(162)
        choice.setAccessibleName(label)
        choice.setPlaceholderText("未读取")
        for value, text in options.items():
            choice.addItem(text, value)
        choice.activated.connect(lambda: self.choose(key, position, choice.currentData()))
        self.fields[key, position] = choice
        self.row(box, label, choice, divider)

    def toggle_field(self, box, key, label, position=0, on_value=0, divider=False):
        toggle = Toggle(label, on_value)
        toggle.clicked.connect(lambda: self.choose(key, position, toggle.currentData()))
        self.fields[key, position] = toggle
        self.row(box, label, toggle, divider)
        return toggle

    def sound_page(self):
        page = self.page("声音")
        box = self.card(page, "环境声音控制")
        self.details = QLabel(objectName="note")
        box.addWidget(self.details)
        segment = QFrame(objectName="segments")
        modes = QHBoxLayout(segment)
        modes.setContentsMargins(4, 4, 4, 4)
        modes.setSpacing(0)
        self.mode_buttons = {}
        for key, text in MODE_LABELS.items():
            btn = QPushButton("环境声音" if key == "amb" else text, checkable=True, objectName="segment")
            btn.setFixedHeight(39)
            btn.setSizePolicy(QSizePolicy.Ignored, QSizePolicy.Fixed)
            btn.clicked.connect(lambda checked, k=key: self.run_shortcut(k))
            modes.addWidget(btn, 1)
            self.mode_buttons[key] = btn
        box.addWidget(segment)
        self.ambient_options = QWidget()
        ambient = QVBoxLayout(self.ambient_options)
        ambient.setContentsMargins(0, 4, 0, 0)
        self.level_label = QLabel(objectName="note")
        self.level = QSlider(Qt.Horizontal)
        self.level.setAccessibleName("环境声音等级")
        self.level.setRange(1, 20)
        self.level.setFixedHeight(26)
        self.level.valueChanged.connect(lambda n: self.level_label.setText(f"环境声音等级 · {n}"))
        self.level.sliderReleased.connect(self.apply_ambient)
        self.level.valueChanged.connect(self.level_changed)
        ambient.addWidget(self.level_label)
        ambient.addWidget(self.level)
        self.focus = Toggle("人声聚焦")
        self.focus.clicked.connect(self.apply_ambient)
        self.row(ambient, "人声聚焦", self.focus)
        box.addWidget(self.ambient_options)
        more = QPushButton("设置  ›", objectName="more")
        box = self.card(page, "智能免摘", more)
        self.toggle_field(box, "chat", "开始说话时切换到环境声")
        self.conversation = QWidget()
        config = QVBoxLayout(self.conversation)
        config.setContentsMargins(0, 0, 0, 0)
        self.field(config, "conversation", "语音检测灵敏度", {0:"自动", 1:"高", 2:"低"})
        self.field(config, "conversation", "恢复播放时间", {0:"5 秒", 1:"15 秒", 2:"30 秒", 3:"手动"}, 1)
        box.addWidget(self.conversation)
        self.chat_details = more
        more.setCheckable(True)
        more.toggled.connect(self.configure_chat)
        self.conversation.hide()
        box = self.card(page, "全局快捷键")
        self.shortcut_card = box.parentWidget()
        for i, (keys, _, action) in enumerate(SHORTCUTS[:3]):
            self.row(box, "关闭" if i == 2 else action, QLabel(keys, objectName="keyCap"), divider=i > 0)
        self.shortcut_row(page, "自动场景   ›", 7)

    def configure_chat(self, visible):
        self.conversation.setVisible(visible)
        self.chat_details.setText("收起" if visible else "设置  ›")
        # Shortcuts also live in Preferences and stay registered when hidden here.
        self.shortcut_card.setVisible(not (self.height() < 715 and not self.ambient_options.isHidden() and visible))

    def eq_page(self):
        page = self.page("均衡器")
        self.eq_label = QLabel(objectName="note")
        box = self.card(page, "均衡器", self.eq_label)
        self.eq_defaults = {Sony.encode_eq_preset(p): name for p, name in zip(EqPreset, PRESET_NAMES)}
        self.presets = EqLibrary(self.prefs, self.peer.send)
        self.editing_preset = None
        self.pending_preset = None
        self.eq_display = None
        self.filling_sliders = False
        self.eq_timer = QTimer(self, singleShot=True, interval=240)
        self.eq_timer.timeout.connect(self.apply_pending_curve)
        self.queued_eq = None
        self.can_save_curve = False
        presets = Chips({})
        presets.picked.connect(self.pick_preset)
        self.fields["eq", 0] = presets
        self.rebuild_presets()
        box.addWidget(presets)
        grid = QGridLayout()
        self.bands = []
        self.band_values = []
        for i, name in enumerate(("400", "1k", "2.5k", "6.3k", "16k", "Clear Bass")):
            vertical = i < 5
            slider = QSlider(Qt.Vertical if vertical else Qt.Horizontal)
            slider.setRange(-10, 10)
            slider.setAccessibleName(name)
            slider.setFixedHeight(106 if vertical else 26)
            self.bands.append(slider)
            slider.valueChanged.connect(self.preview_eq)
            slider.sliderReleased.connect(self.preview_eq)
            if vertical:
                slider.setFixedWidth(30)
                number = QLabel("—", objectName="gain")
                self.band_values.append(number)
                slider.valueChanged.connect(lambda n, label=number: label.setText(gain_label(n)))
                grid.addWidget(number, 0, i, Qt.AlignCenter)
                grid.addWidget(slider, 1, i, Qt.AlignCenter)
                grid.addWidget(QLabel(name, objectName="foot"), 2, i, Qt.AlignCenter)
        self.curve = Meter(self.bands[:5])
        box.addWidget(self.curve)
        box.addLayout(grid)
        self.bass_label = QLabel("Clear Bass · 0", objectName="note")
        slider = self.bands[-1]
        slider.valueChanged.connect(lambda n: self.bass_label.setText(f"Clear Bass · {gain_label(n)}"))
        box.addWidget(self.bass_label)
        box.addWidget(slider)
        self.save_eq = QPushButton("保存到当前槽位", objectName="primary")
        self.save_eq.clicked.connect(self.apply_eq)
        box.addWidget(self.save_eq)
        box = self.card(page, None)
        self.toggle_field(box, "dsee", "DSEE Extreme", on_value=1)

    def device_page(self):
        root = self.page("设备")
        page, controls, voice = self.sections(root, ("概览", "按键", "语音"))
        box = self.card(page, None)
        battery = QHBoxLayout()
        battery.setSpacing(16)
        self.battery_meter = Meter()
        battery.addWidget(self.battery_meter)
        text = QVBoxLayout()
        percent = QHBoxLayout()
        percent.setSpacing(2)
        self.battery_number = QLabel("—", objectName="number")
        percent.addWidget(self.battery_number)
        percent.addWidget(QLabel("%", objectName="unit"), alignment=Qt.AlignBottom)
        percent.addStretch()
        text.addLayout(percent)
        self.estimate = QLabel(objectName="note")
        text.addWidget(self.estimate)
        battery.addLayout(text, 1)
        box.addLayout(battery)
        box = self.card(page, "设备信息")
        self.model_label = QLabel(objectName="value")
        self.firmware = QLabel(objectName="value")
        self.codec = QLabel(objectName="value")
        self.row(box, "型号", self.model_label)
        self.row(box, "固件", self.firmware, divider=True)
        self.row(box, "耳机音源编码", self.codec, divider=True)
        box = self.card(page, "佩戴检测")
        self.toggle_field(box, "pause", "摘下时暂停播放")
        self.field(box, "power", "自动关机", POWER, divider=True)
        self.shortcut_row(page, "收听与电量历史   ›", 8)
        box = self.card(controls, "按键与触控")
        self.toggle_field(box, "touch", "触控面板", 1)
        self.field(box, "cycle", "NC/AMB 按键循环",
                   {1:"降噪 / 环境声 / 关闭", 2:"降噪 / 环境声", 3:"降噪 / 关闭", 4:"环境声 / 关闭"}, divider=True)
        box = self.card(voice, "语音")
        self.field(box, "assistant", "语音助手", {48:"系统默认", 49:"Google Assistant", 50:"Alexa", 51:"腾讯小微", 255:"关闭"})
        self.toggle_field(box, "guidance", "通知与语音指导", divider=True)
        self.guidance_volume = QWidget()
        volume = QVBoxLayout(self.guidance_volume)
        volume.setContentsMargins(0, 0, 0, 0)
        self.field(volume, "volume", "指导音量", {n % 256: gain_label(n) for n in range(-2, 3)}, divider=True)
        box.addWidget(self.guidance_volume)
        box = self.card(controls, "Quick Access")
        self.field(box, "quick", "双击", QUICK, 1)
        self.field(box, "quick", "三击", QUICK, 2, divider=True)
        self.quick_note = QLabel(objectName="note")
        box.addWidget(self.quick_note)

    def open_connection(self):
        if self.online or self.peer.online:
            self.nav.button(3).click()
        else:
            self.toggle_link()

    def connection_page(self, addresses):
        page = self.page("设备连接")
        box = self.card(page, "蓝牙")
        self.connection = QLabel(objectName="value")
        self.row(box, "状态", self.connection)
        self.field(box, "quality", "连接质量", {0:"音质优先", 1:"连接稳定优先"}, divider=True)
        self.ldac_details = QPushButton("如何开启", objectName="more")
        self.ldac_details.setAccessibleName("LDAC 高清音频设置")
        self.ldac_details.setCheckable(True)
        self.row(box, "LDAC 高清音频", self.ldac_details, divider=True)
        panel = QWidget()
        content = QVBoxLayout(panel)
        content.setContentsMargins(0, 0, 0, 0)
        self.ldac_help = QLabel(objectName="note")
        self.ldac_help.setWordWrap(True)
        content.addWidget(self.ldac_help)
        actions = QHBoxLayout()
        self.ldac_quality = QPushButton("切换到音质优先", objectName="primary")
        self.ldac_quality.clicked.connect(lambda: self.choose("quality", 0, 0))
        actions.addWidget(self.ldac_quality)
        self.ldac_check = QPushButton("重新检查编码")
        self.ldac_check.clicked.connect(lambda: self.submit(self.bt.read_setting, "codec"))
        actions.addWidget(self.ldac_check)
        content.addLayout(actions)
        box.addWidget(panel)
        panel.hide()
        self.ldac_details.toggled.connect(panel.setVisible)
        self.ldac_details.toggled.connect(lambda: self.refresh(force=True))
        self.toggle_field(box, "multipoint", "多点连接", 1, divider=True)
        box = self.card(page, "控制连接")
        row = QHBoxLayout()
        self.address = DropChoice()
        self.address.setEditable(True)
        self.address.lineEdit().setPlaceholderText("选择或输入耳机蓝牙地址")
        self.address.addItems(addresses)
        saved = self.prefs.value("address", "")
        if saved:
            self.address.setCurrentText(saved)
        row.addWidget(self.address, 1)
        self.connect_button = QPushButton("连接耳机", objectName="primary")
        self.connect_button.clicked.connect(self.toggle_link)
        self.link = self.connect_button
        row.addWidget(self.connect_button)
        box.addLayout(row)
        box = self.card(page, "已连接设备")
        self.devices = DropChoice()
        self.devices.setPlaceholderText("未读取")
        sources = QHBoxLayout()
        sources.addWidget(self.devices, 1)
        self.switch_device = QPushButton("切换音源")
        self.switch_device.clicked.connect(self.switch_audio)
        self.devices.currentIndexChanged.connect(self.update_switch_button)
        sources.addWidget(self.switch_device)
        box.addLayout(sources)
        self.field(box, "automatic", "播放锁定", {0:"锁定当前音源", 1:"允许自动切换"})
        self.reload = QPushButton("刷新耳机状态", objectName="more")
        self.reload.clicked.connect(self.refresh_settings)
        links = QHBoxLayout()
        self.shortcut_row(links, "媒体与播报   ›", 6)
        links.addStretch()
        links.addWidget(self.reload)
        page.addLayout(links)

    def preferences_page(self):
        page = self.page("应用设置")
        box = self.card(page, "外观")
        box.addWidget(QLabel("耳机配色", objectName="note"))
        self.finish_picker = Chips({name: item["name"] for name, item in PALETTES.items()})
        self.finish_picker.picked.connect(self.select_finish)
        box.addWidget(self.finish_picker)
        live = Toggle("3D 模型")
        live.setChecked(self.prefs.value("ui/live", True, type=bool))
        live.toggled.connect(self.toggle_stage)
        self.row(box, "3D 模型", live, divider=True)
        box = self.card(page, "行为")
        self.behavior = DropChoice()
        for name, key in (("询问我", "ask"), ("收至托盘", "tray"), ("退出程序", "quit")):
            self.behavior.addItem(name, key)
        self.behavior.setCurrentIndex(self.behavior.findData(self.prefs.value("close", "ask")))
        self.behavior.currentIndexChanged.connect(self.save_behavior)
        self.row(box, "关闭窗口时", self.behavior)
        box = self.card(page, "全局快捷键")
        for i, (keys, _, action) in enumerate(SHORTCUTS):
            self.row(box, action, QLabel(keys, objectName="value"), divider=i > 0)
        self.key_info = QLabel(objectName="note")
        box.addWidget(self.key_info)
        quit_button = QPushButton("退出 XM5 Connect")
        quit_button.clicked.connect(self.quit_app)
        page.addWidget(quit_button)
        page.addWidget(QLabel("模型改编自 Angelica_Andreasson 的 Sony wh 1000xm5 · CC BY 4.0", objectName="note"))

    def sync_page(self):
        page = self.page("手机协同")
        box = self.card(page, "局域网同步")
        self.network_status = QLabel("打开手机 App 后，在同一局域网选择手机。", objectName="note")
        self.network_status.setWordWrap(True)
        box.addWidget(self.network_status)
        row = QHBoxLayout()
        self.host = DropChoice()
        self.host.setEditable(True)
        self.host.lineEdit().setPlaceholderText("选择发现的手机或填写 IPv4 地址")
        self.host.setEditText(self.peer.host)
        row.addWidget(self.host, 1)
        self.pair_button = QPushButton("连接手机", objectName="primary")
        self.pair_button.clicked.connect(self.start_pair)
        row.addWidget(self.pair_button)
        box.addLayout(row)
        self.code = QLabel(objectName="title")
        self.code.setAlignment(Qt.AlignCenter)
        box.addWidget(self.code)
        self.code.hide()
        controls = QHBoxLayout()
        self.allow = QPushButton("配对码一致，允许连接")
        self.allow.clicked.connect(self.accept_pair)
        self.decline = QPushButton("取消")
        self.decline.clicked.connect(self.cancel_pair)
        for item in (self.allow, self.decline):
            controls.addWidget(item)
            item.hide()
        box.addLayout(controls)
        self.qr_box = self.card(page, "手机扫码配对")
        self.interfaces = DropChoice()
        for interface in QNetworkInterface.allInterfaces():
            if not interface.flags() & QNetworkInterface.IsUp:
                continue
            for entry in interface.addressEntries():
                addr = entry.ip().toString()
                if local_ip(addr):
                    self.interfaces.addItem(interface.humanReadableName()+"  ·  "+addr, addr)
        self.qr_box.addWidget(self.interfaces)
        self.qr_button = QPushButton("生成二维码")
        self.qr_button.setEnabled(self.interfaces.count() > 0)
        self.qr_button.clicked.connect(lambda: self.peer.qr(self.interfaces.currentData()))
        self.qr_box.addWidget(self.qr_button)
        self.qr_box.parentWidget().setVisible(not self.peer.pin)
        self.eq_sync = self.card(page, "同步内容")
        self.eq_sync_status = QLabel(objectName="note")
        self.eq_sync.addWidget(self.eq_sync_status)
        self.sync_now = QPushButton("重新同步")
        self.sync_now.clicked.connect(self.sync_settings)
        self.eq_sync.addWidget(self.sync_now)
        self.eq_sync.parentWidget().hide()
        box = self.card(page, "耳机设置连接")
        self.owner_card = box.parentWidget()
        self.owner = QLabel("尚未连接协同")
        box.addWidget(self.owner)
        row = QHBoxLayout()
        self.phone_take = QPushButton("交给手机")
        self.pc_take = QPushButton("电脑接管")
        self.phone_take.clicked.connect(lambda: self.request_move("wantPhone"))
        self.pc_take.clicked.connect(lambda: self.request_move("wantPC"))
        for btn in (self.phone_take, self.pc_take):
            row.addWidget(btn)
            btn.setEnabled(False)
        box.addLayout(row)
        self.forget = QPushButton("解除手机配对")
        self.forget.setEnabled(bool(self.peer.pin))
        self.forget.clicked.connect(self.forget_phone)
        page.addWidget(self.forget)

    def sync_settings(self):
        if not self.peer.online or self.mismatch or self.moving or self.busy:
            return
        self.presets.network("ready", None)
        self.eq_sync_status.setText("正在核对均衡器预设…")
        self.history.request_sync()
        if self.pc_owner:
            self.report_pc(True)
        else:
            self.peer.send("resync")
        if self.online:
            self.refresh_settings()

    def update_sync_status(self):
        linked = self.peer.online and not self.mismatch
        self.eq_sync.parentWidget().setVisible(linked)
        self.host.setVisible(not linked)
        self.pair_button.setVisible(not linked)
        available = linked and not self.busy and not self.moving
        self.phone_take.setEnabled(available and (self.pc_owner or not self.online))
        self.pc_take.setEnabled(available and not self.pc_owner)
        self.sync_now.setEnabled(available and not self.refresh_queue)
        if self.presets.linked:
            self.eq_sync_status.setText(f"耳机设置与历史记录  ·  {len(self.presets.local)} 个自建 EQ 预设")
        else:
            self.eq_sync_status.setText("耳机设置与历史记录  ·  等待手机确认 EQ 同步")

    def start_pair(self):
        if not self.address.currentText().strip():
            self.network_status.setText("请先在设备连接页选择耳机")
            return
        if self.mismatch:
            self.peer.cancel()
            return
        self.peer.invite(self.host.currentText().strip())

    def accept_pair(self):
        self.peer.confirm()
        self.allow.hide()
        self.network_status.setText("请在手机上确认相同配对码")

    def cancel_pair(self):
        self.peer.cancel()
        self.clear_pair()
        self.network_status.setText("已取消")

    def clear_pair(self):
        self.code.hide()
        self.qr_box.parentWidget().setVisible(not self.peer.pin)
        self.owner_card.show()
        self.forget.show()
        self.allow.hide()
        self.decline.hide()

    def forget_phone(self):
        if QMessageBox.question(self, "解除配对", "解除与手机的授权？离线时还需在手机端解除配对。") == QMessageBox.Yes:
            self.peer.forget()
            self.network_event("offline", "")

    def request_move(self, op):
        if self.busy or self.moving or self.mismatch:
            return
        if self.peer.send(op):
            self.owner.setText("正在等待对端确认")
        else:
            self.owner.setText("协同已断开")

    def report_pc(self, all_settings=False):
        if not self.pc_owner or not self.peer.online:
            return
        reports = self.local.reports()
        if self.local.get_state().connection_state != "CONNECTED":
            self.pc_owner = False
            # A simultaneous Wi-Fi loss must not erase the last verified
            # owner's retry. Give the phone time to finish a requested reclaim.
            self.reconnect_address = self.address.currentText().strip().upper()
            if self.peer.send("pcLost"):
                self.retry_at = max(self.retry_at, time.monotonic() + 15)
            elif self.peer.ws is not None:
                self.pool.submit(self.peer.ws.close)
            self.owner.setText("耳机设置连接已断开")
            return
        source_changed = reports.get("devices") != self.shared.get("devices")
        for key in sorted(reports, key=lambda k: k == "codec"):
            raw = reports[key]
            if all_settings or raw != self.shared.get(key) or (key == "codec" and source_changed):
                query = QUERIES[key]
                header = bytes((query.payload[0]+1, query.payload[1]))
                if not self.peer.send("frame", table=query.data_type, data=(header+raw).hex()):
                    # Leave the delta dirty until it has actually been sent.
                    return
        self.shared = reports

    def check_sync(self, now):
        # The socket thread can authorize a replacement before Qt handles ready.
        if self.health_ws is None or self.health_ws is not self.peer.ws:
            return
        if not self.peer.online or not self.peer.checks_enabled or self.moving or self.mismatch:
            return
        if now < self.check_at:
            return
        self.check_at = now + 3
        if now - self.checked_at > 9:
            # WebSocket pongs alone do not prove Android is processing app data.
            self.checked_at = now
            self.pool.submit(self.health_ws.close)
            return
        self.check_number += 1
        self.peer.send("checkState", seq=self.check_number, direct=self.pc_owner,
                       signature=state_signature(self.bt.reports()))

    def network_event(self, op, data):
        if self.ending:
            return
        if op == "audioLog":
            self.peer.connection_log(data)
            return
        if op == "localAudio" and self.yielded_address:
            self.check_returned_output(data.get("output"))
        if op in ("ready", "take", "release", "restore", "idle", "mismatch", "probe", "snapshot",
                  "phone", "command", "qualityChanging") and isinstance(data, tuple):
            ws, data = data
            if ws is not self.peer.ws or not self.peer.online:
                return
        if op == "qualityChanging":
            if self.bt is self.peer.remote and not self.mismatch:
                self.quality_changing()
            return
        if op == "stateResult":
            ws, result = data
            if ws is not self.peer.ws or result.get("seq") != self.check_number:
                return
            self.checked_at = time.monotonic()
            if self.pc_owner and not self.moving and result.get("resend") is True:
                self.report_pc(True)
            return
        if op in ("ready", "offline", "mismatch", "take", "release", "restore", "phone", "idle", "snapshot"):
            self.shared = {}
            self.checked_at = time.monotonic()
            self.check_at = self.checked_at + 2
            self.pending_mode = None
            self.save_pending_curve()
            self.pending_preset = None
            self.next_probe = time.monotonic() + 3
            self.probe_after.clear()
            if op != "phone" or self.bt is not self.peer.remote:
                self.refresh_queue.clear()
                self.probe_failures = 0
            if op in ("ready", "offline", "mismatch"):
                self.phone_codec = None
                self.last_phone_codec = None
            if op in ("ready", "snapshot", "phone", "release", "idle"):
                self.reconnect_address = None
                self.info.clear()
            if op in ("snapshot", "phone", "idle", "take", "restore", "release"):
                self.reset_control_retry()
        if op == "mediaState":
            allowed = ("SBC", "AAC", "LDAC")
            current = data.get("phoneCodec")
            last = data.get("lastPhoneCodec")
            codecs = (current if current in allowed else None, last if last in allowed else None)
            if codecs != (self.phone_codec, self.last_phone_codec):
                self.phone_codec, self.last_phone_codec = codecs
                self.refresh(force=True)
        self.controls.network(op, data)
        self.history.network(op, data)
        if op != "ready" and self.presets.network(op, data):
            item_id = data["item"]["id"]
            if item_id in ("@active", self.editing_preset):
                self.eq_timer.stop()
                self.pending_preset = None
                self.eq_display = None
            self.rebuild_presets()
            self.refresh(force=True)
            return
        if op == "eqReady":
            self.update_sync_status()
        if op in ("phone", "idle", "snapshot", "mismatch"):
            self.moving = False
        if op == "found":
            if self.host.findText(data) == -1:
                self.host.addItem(data)
        elif op == "notice":
            self.clear_pair()
            self.network_status.setText(data)
        elif op == "reauthorize":
            self.clear_pair()
            self.network_status.setText("授权不一致，请点「重新核对」并在两端确认相同配对码。")
            self.info.setText("请前往「同步」核对授权")
            self.pair_button.setText("重新核对")
            if self.peer.host:
                self.host.setEditText(self.peer.host)
            self.pair_button.setEnabled(True)
        elif op == "qr":
            qr = qrcode.QRCode(box_size=1, border=4)
            qr.add_data(data)
            grid = qr.get_matrix()
            pixmap = QPixmap(len(grid)*4, len(grid)*4)
            pixmap.fill(Qt.white)
            painter = QPainter(pixmap)
            for y, line in enumerate(grid):
                for x, pixel in enumerate(line):
                    if pixel:
                        painter.fillRect(x*4, y*4, 4, 4, Qt.black)
            painter.end()
            self.qr_box.parentWidget().hide()
            self.owner_card.hide()
            self.forget.hide()
            self.code.setPixmap(pixmap)
            self.code.show()
            self.decline.show()
            self.network_status.setText("在手机的电脑协同页扫码。二维码 90 秒内有效。")
        elif op == "scan":
            self.host.setEditText(data)
            self.start_pair()
        elif op == "confirm":
            self.qr_box.parentWidget().hide()
            self.owner_card.hide()
            self.forget.hide()
            self.network_status.setText("请核对手机上的配对码")
            self.code.setText(data)
            self.code.show()
            self.allow.show()
            self.decline.show()
            self.nav.button(5).click()
            self.restore()
        elif op in ("ready", "offline"):
            self.clear_pair()
            self.health_ws = None
            if op == "offline" and self.pc_owner:
                self.reconnect_address = self.address.currentText().strip().upper()
            self.pc_owner = False
            self.moving = False
            self.mismatch = False
            self.forget.setEnabled(bool(self.peer.pin))
            self.qr_box.parentWidget().setVisible(not self.peer.pin)
            linked = op == "ready"
            self.pair_button.setEnabled(not linked)
            if not linked:
                self.pair_button.setText("重新核对" if self.peer.authorization_lost else "连接手机")
            if linked:
                self.pair_button.setText("连接手机")
                self.host.setEditText(data)
                self.network_status.setText("已连接手机")
                self.network_status.setToolTip(data)
                state = self.local.get_state().connection_state
                direct = state == "CONNECTED" and "ambient" in self.local.reports()
                connecting = not direct and (self.connecting or self.reconnecting or state in ("CONNECTING", "CONNECTED"))
                ws = self.peer.ws
                if self.peer.send("sync", commandAck=True, address=self.address.currentText().strip().upper(),
                                  direct=direct, connecting=connecting):
                    self.health_ws = ws
                elif ws is not None:
                    self.pool.submit(ws.close)
                self.presets.network("ready", data)
            else:
                if self.bt is self.peer.remote:
                    self.waiting_takeover = True
                    self.bt = self.local
                self.owner.setText("协同已断开")
                self.network_status.setToolTip("")
                if self.network_status.text() == "已连接手机":
                    self.network_status.setText("等待已配对的手机" if self.peer.pin else "已取消配对")
            self.refresh(force=True)
        elif not self.peer.online:
            return
        elif op == "mismatch":
            self.mismatch = True
            self.refresh(force=True)
            self.owner.setText("请选择与手机相同的耳机，再点连接手机")
            self.address.setEnabled(True)
            self.pair_button.setEnabled(True)
            self.phone_take.setEnabled(False)
            self.pc_take.setEnabled(False)
            self.update_sync_status()
        elif op in ("phone", "idle"):
            self.pc_owner = False
            self.bt = self.peer.remote if op == "phone" else self.local
            self.phone_loading_until = time.monotonic() + 8 if op == "phone" else 0.0
            if self.local.get_state().connection_state in ("CONNECTING", "CONNECTED"):
                # A phone with real readback beats an unverified local dial.
                # Closing the pending socket also invalidates its late completion.
                self.local.disconnect()
            self.owner.setText("手机直连 · 电脑遥控" if op == "phone" else "手机未连接耳机")
            self.waiting_takeover = False
            self.refresh(force=True)
        elif op in ("take", "restore", "release"):
            self.pc_owner = False
            self.owner.setText("正在核对设置连接…")
            self.bt = self.local
            self.moving = True
            self.refresh(force=True)
            self.pool.submit(self.move_connection, op, self.address.currentText().strip().upper(),
                             self.peer.ws).add_done_callback(self.move_done.emit)
        elif op == "snapshot":
            self.pc_owner = True
            self.queue_missing_settings()
            self.bt = self.local
            self.owner.setText("电脑直连 · 手机遥控")
            self.report_pc(True)
            self.refresh(force=True)
        elif op == "probe":
            # A socket opens before the first live readback. Allow an ongoing
            # handshake to finish instead of confirming ownership prematurely.
            if self.local.get_state().connection_state != "CONNECTED":
                self.peer.send("released")
            elif "ambient" in self.local.reports():
                self.peer.send("taken")
        elif op == "command" and self.pc_owner:
            try:
                frame = decode_packet(data)
            except ValueError as error:
                self.network_status.setText(str(error))
                self.peer.send("error")
                return
            ws = self.peer.ws
            request = data.get("id")
            generation = self.local.generation
            def handle():
                if self.local.generation != generation or self.moving:
                    return ws, request, False, "耳机连接已更改"
                ok, message = self.handle_remote(frame, ws)
                return ws, request, ok, message
            self.pool.submit(handle).add_done_callback(self.remote_done.emit)
        elif op == "error":
            self.info.setText("手机未确认操作，已停止重试")

    def handle_remote(self, frame, ws):
        key = query_for(frame)
        if not self.pc_owner or not key or ws is not self.peer.ws:
            return False, "连接已更改或不支持此指令"
        command = V2Command(frame.data_type, frame.payload, "PHONE_" + key, key)
        if command.payload == QUERIES[key].payload:
            return self.local.read_setting(key)
        if key == "ambient":
            return self.local.send_command(command)
        if key == "quality":
            return self.write_quality(self.local, command)
        return self.local.write_setting(key, command)

    def quality_changing(self):
        now = time.monotonic()
        # An Android relay may echo our preflight just before its actual write.
        if now - self.quality_started < 1:
            return
        self.quality_started = now
        self.controls.audio.quality_changing()

    def write_quality(self, backend, command):
        if command.payload not in (b"\xe8\x00\x00", b"\xe8\x00\x01"):
            return False, "连接质量参数无效"
        if backend is self.local and backend.reports().get("quality", b"")[:1] == command.payload[2:]:
            # A peer can request the value we already have. Confirm it before
            # skipping SET, since SET itself can restart Bluetooth audio.
            ok, message = backend.read_setting("quality")
            if not ok:
                return False, message
            if backend.reports().get("quality", b"")[:1] == command.payload[2:]:
                return True, "连接质量未更改"
        self.quality_changing()
        if backend is self.local and self.pc_owner and self.peer.online:
            # The headset may drop RFCOMM before the first ACK or readback.
            self.peer.send("qualityChanging")
        return backend.write_setting("quality", command)

    def remote_result(self, future):
        if self.ending or future.cancelled():
            return
        ws, request, ok, message = future.result()
        if ws is not self.peer.ws:
            return
        if self.pc_owner:
            self.report_pc(True)
        if type(request) is int:
            self.peer.send("done", id=request, ok=ok and self.pc_owner)
        elif not ok:
            self.peer.send("error")
        if not ok:
            self.info.setText(message)
        self.refresh(force=True)

    def move_connection(self, op, address, ws):
        if ws is not self.peer.ws:
            return None
        if op == "release":
            self.local.disconnect()
            return ws, "released", "电脑已释放设置连接"
        if self.local.get_state().connection_state == "CONNECTED":
            ok, message = self.local.read_setting("ambient")
        else:
            ok, message = self.load_settings(address)
        if not ok:
            self.local.disconnect()
        return ws, "taken" if ok else ("failed" if op == "take" else "restoreFailed"), message

    def after_move(self, future):
        outcome = future.result()
        if outcome is None:
            return
        ws, response, message = outcome
        if self.peer.ws is ws:
            self.peer.send(response)
            if response == "restoreFailed":
                # Older phone versions don't finish an unsuccessful restore
                # with an idle packet. Leave manual takeover available.
                self.moving = False
                self.owner.setText("未恢复连接，可重新接管")
            self.info.setText(message)
        self.refresh(force=True)

    def create_tray(self):
        self.tray = QSystemTrayIcon(self.windowIcon(), self)
        self.menu = TrayMenu(self)
        self.menu.setObjectName("trayMenu")
        self.menu.addAction("打开 XM5 Connect", self.open_from_tray)
        self.tray_activation = QTimer(self)
        self.tray_activation.setSingleShot(True)
        self.tray_activation.timeout.connect(lambda: self.restore(from_tray=True))
        self.tray_link = self.menu.addAction("连接耳机", self.toggle_link)
        self.menu.addSeparator()
        group = QActionGroup(self)
        self.actions = {}
        for key, text in MODE_LABELS.items():
            action = self.menu.addAction(text)
            action.setCheckable(True)
            action.triggered.connect(lambda checked, k=key: self.run_shortcut(k))
            group.addAction(action)
            self.actions[key] = action
        self.menu.addSeparator()
        self.menu.addAction("退出", self.quit_app)
        self.tray.setContextMenu(self.menu)
        self.tray.activated.connect(self.tray_click)
        self.tray.show()

    def tray_click(self, reason):
        if reason in (QSystemTrayIcon.Trigger, QSystemTrayIcon.DoubleClick):
            self.open_from_tray()

    def open_from_tray(self):
        # Let the tray popup finish releasing focus before activating the app.
        self.menu.close()
        self.tray_activation.start(0)

    def restore(self, *, from_tray=False):
        if self.ending:
            return
        if self.isMinimized():
            self.setWindowState(self.windowState() & ~Qt.WindowMinimized)
        self.show()
        target = QApplication.activeModalWidget() or self
        target.raise_()
        target.activateWindow()
        if from_tray and QApplication.platformName() == "windows":
            self.activate_from_tray(target)

    @staticmethod
    def activate_from_tray(target):
        user32 = ctypes.windll.user32
        hwnd = ctypes.c_void_p(int(target.winId()))
        # STARTUPINFO can hide the first native window even when Qt reports it visible.
        if user32.IsIconic(hwnd):
            user32.ShowWindow(hwnd, 9)  # SW_RESTORE
        elif not user32.IsWindowVisible(hwnd):
            user32.ShowWindow(hwnd, 5)  # SW_SHOW
        if user32.SetForegroundWindow(hwnd):
            return
        # Explorer may still own keyboard focus after closing the overflow flyout.
        # Raise only on an explicit tray click, preserving geometry and normal z-order.
        if not target.windowFlags() & Qt.WindowStaysOnTopHint:
            keep_bounds = 0x0001 | 0x0002 | 0x0010 | 0x0200  # NOSIZE, NOMOVE, NOACTIVATE, NOOWNERZORDER
            user32.SetWindowPos(hwnd, ctypes.c_void_p(-1), 0, 0, 0, 0, keep_bounds)  # HWND_TOPMOST
            user32.SetWindowPos(hwnd, ctypes.c_void_p(-2), 0, 0, 0, 0, keep_bounds)  # HWND_NOTOPMOST
        if not user32.SetForegroundWindow(hwnd):
            QApplication.alert(target, 1500)

    def save_behavior(self):
        self.prefs.setValue("close", self.behavior.currentData())
        self.prefs.sync()

    def closeEvent(self, event):
        if self.ending:
            event.accept()
            return
        event.ignore()
        choice = self.behavior.currentData()
        if choice == "ask":
            dialog = QMessageBox(self)
            dialog.setWindowTitle("关闭 XM5 Connect")
            dialog.setText("关闭窗口后如何处理？")
            dialog.setInformativeText("将记住这次选择，可在应用设置中修改。")
            hide = dialog.addButton("收至托盘", QMessageBox.AcceptRole)
            leave = dialog.addButton("退出程序", QMessageBox.DestructiveRole)
            cancel = dialog.addButton("取消", QMessageBox.RejectRole)
            dialog.setEscapeButton(cancel)
            dialog.exec()
            if dialog.clickedButton() not in (hide, leave):
                return
            choice = "tray" if dialog.clickedButton() == hide else "quit"
            self.behavior.setCurrentIndex(self.behavior.findData(choice))
        if choice == "tray":
            if not QSystemTrayIcon.isSystemTrayAvailable():
                self.info.setText("系统托盘不可用，请在应用设置中选择退出。")
                return
            self.hide()
        else:
            self.quit_app()

    def quit_app(self):
        self.shutdown()
        QApplication.quit()

    def shutdown(self):
        if self.ending:
            return
        self.ending = True
        self.timer.stop()
        self.monitor.stop()
        self.save_pending_curve()
        self.stage.set_active(False)
        self.tray_activation.stop()
        self.tray.hide()
        self.history.close()
        self.controls.timer.stop()
        self.controls.audio.stop()
        self.keys.stop()
        self.peer.close()
        self.pool.shutdown(wait=True, cancel_futures=True)
        self.local.disconnect()
        self.prefs.sync()

    def submit(self, operation, *args):
        if self.busy or self.ending:
            return
        self.busy = True
        backend = self.bt
        self.command_source = (backend, backend.generation)
        self.info.setText("正在重连耳机…" if self.reconnecting else "")
        self.refresh(force=True)
        def run():
            if self.ending or self.moving or backend is not self.bt or backend.generation != self.command_source[1]:
                return False, "连接已更改，未发送设置"
            if self.reconnecting and self.peer.online:
                return False, "手机协同已恢复"
            return operation(*args)
        self.pool.submit(run).add_done_callback(self.completed.emit)

    def finish(self, future):
        if self.ending:
            return
        self.busy = False
        try:
            ok, message = future.result()
        except (OSError, ValueError, RuntimeError) as exc:
            ok, message = False, f"操作失败 · {exc}"
        backend, generation = self.command_source
        changed = backend is not self.bt or generation != backend.generation
        link_attempt = self.connecting or self.reconnecting
        self.refresh(force=True)
        if link_attempt and self.online and ok and self.bt is self.local:
            self.queue_missing_settings()
            address = self.address.currentText().strip().upper()
            self.prefs.setValue("address", address)
            self.reconnect_address = address if not self.peer.online else None
            if self.connecting:
                self.nav.button(0).click()
        elif self.reconnecting and not self.online and self.reconnect_address:
            self.retry_count += 1
            delay = (1, 2, 4, 8, 20)[min(self.retry_count - 1, 4)]
            self.retry_at = max(self.retry_at, time.monotonic() + delay)
            message = "等待蓝牙恢复，将自动重连"
        self.connecting = self.reconnecting = False
        if not ok and not changed and self.online and "ambient" not in backend.received:
            self.probe_after.pop("ambient", None)
            self.next_probe = 0
        if (link_attempt and backend is self.bt and not self.moving) or not changed:
            if "ACK timeout" in message or "readback timeout" in message:
                message = "耳机响应超时，请检查连接"
            elif "different NC/AMB" in message:
                message = "耳机未确认环境声设置，已按实际状态刷新"
            if not self.yielded_address:
                self.info.setText("" if ok else message)
            if not ok and not self.isVisible() and not self.reconnect_address and not self.yielded_address:
                self.tray.showMessage("XM5 Connect", message, QSystemTrayIcon.Warning)
        pending, self.pending_mode = self.pending_mode, None
        if pending and not changed and self.online and not self.moving:
            self.run_shortcut(pending)

    def toggle_link(self):
        if self.busy:
            return
        if self.moving or self.mismatch:
            return
        if self.peer.online:
            self.request_move("wantPhone" if self.pc_owner else "wantPC")
            return
        self.reset_control_retry()
        if self.online:
            self.prefs.setValue("resumeDirect", False)
            self.reconnect_address = None
            self.quality_started = -45.0
            self.controls.audio.recovery_cancel.set()
            self.submit(self.release)
            return
        address = self.address.currentText().strip().upper()
        if not re.fullmatch(r"(?:[0-9A-F]{2}:){5}[0-9A-F]{2}", address):
            self.restore()
            self.nav.button(3).click()
            self.info.setText("请选择已配对的耳机或输入蓝牙地址，例如 AA:BB:CC:DD:EE:FF。")
            return
        self.prefs.setValue("resumeDirect", True)
        self.reconnect_address = address
        self.retry_at = time.monotonic() + 1
        self.connecting = True
        self.submit(self.load_settings, address)

    def release(self):
        self.bt.disconnect()
        return True, "已释放耳机设置连接，系统蓝牙保持不变"

    def load_settings(self, address=None):
        backend = self.local if address else self.bt
        if address:
            return backend.connect(address, essentials_only=True)
        for key, command in QUERIES.items():
            if key == "volume" or (address and key in backend.reports()):
                continue
            if self.ending:
                return False, "正在退出"
            if not address and backend is not self.bt:
                return False, "连接已更改"
            if backend is self.peer.remote:
                ok, message = backend.read_setting(key)
            else:
                ok, message = backend.send_command(command)
            if not ok and (key == "ambient" or backend.get_state().connection_state != "CONNECTED"):
                return False, message
        return True, "已刷新耳机状态"

    def run_shortcut(self, key):
        if self.busy or self.moving:
            if self.busy and not self.moving and key in MODES and self.online:
                self.pending_mode = key
            return
        if key == "handoff":
            self.toggle_link()
        elif self.waiting_takeover and not self.peer.online and not self.online:
            self.reset_control_retry()
            self.waiting_takeover = False
            self.reconnecting = True
            self.submit(self.take_and_apply, self.address.currentText().strip().upper(), MODES[key])
        elif self.online and "ambient" in self.bt.reports():
            self.submit(self.change_mode, MODES[key])
        else:
            self.info.setText("请先连接耳机")
            if not self.isVisible():
                self.tray.showMessage("XM5 Connect", "请先连接耳机")

    def take_and_apply(self, address, mode):
        ok, message = self.load_settings(address)
        if not ok or self.peer.online:
            return False, message if not ok else "协同已恢复，请核实状态"
        return self.change_mode(mode)

    def change_mode(self, mode):
        backend = self.bt
        if time.monotonic() - backend.received.get("ambient", 0) > 4:
            ok, message = backend.read_setting("ambient")
            if not ok:
                return False, message
        if backend is not self.bt:
            return False, "设置连接已变更，请重新操作"
        state = backend.get_state()
        return backend.set_ambient_sound(mode, state.ambient_sound_level, state.focus_on_voice)

    def level_changed(self):
        if not self.level.isSliderDown() and self.level.isEnabled():
            self.apply_ambient()

    def apply_ambient(self):
        self.submit(self.bt.set_ambient_sound, AmbientSoundMode.AMBIENT_SOUND,
                    self.level.value(), self.focus.isChecked())

    def rebuild_presets(self):
        options = {key: self.presets.aliases.get(str(key), name)
                   for key, name in self.eq_defaults.items() if key not in self.presets.hidden}
        options.update({key: item["name"] for key, item in self.presets.local.items()})
        self.fields["eq", 0].rebuild(options, self.preset_menu)
        if hasattr(self, "controls"):
            self.controls.refresh_presets()

    def save_pending_curve(self):
        # A switch or handoff may beat the short debounce. Save only under the original id.
        if not self.eq_timer.isActive():
            return
        self.eq_timer.stop()
        item = self.presets.local.get(self.editing_preset)
        if item and self.editing_preset == self.presets.active:
            self.presets.put(self.editing_preset, item["name"], [slider.value() for slider in self.bands])

    def pick_preset(self, key):
        self.save_pending_curve()
        self.editing_preset = key if key in self.presets.local else None
        self.pending_preset = self.editing_preset
        self.presets.select(self.editing_preset)
        if self.editing_preset:
            values = self.presets.local[key]["values"]
            command = Sony.set_custom_eq(values[:5], values[5])
            self.submit(self.bt.write_setting, "eq", command)
        else:
            self.choose("eq", 0, key)
        self.refresh(force=True)

    def preset_names(self):
        names = {k: self.presets.aliases.get(str(k), v) for k, v in self.eq_defaults.items()}
        names.update({k: v["name"] for k, v in self.presets.local.items()})
        return names

    def preset_menu(self, key, position):
        curve = [s.value() for s in self.bands]
        menu = QMenu(self)
        names = self.preset_names()
        if key in names:
            menu.addAction(names[key].replace("&", "&&")).setEnabled(False)
            menu.addSeparator()
        add = menu.addAction("存为新预设")
        add.setEnabled(self.can_save_curve)
        rename = remove = update = restore = None
        if key is not None:
            rename = menu.addAction("重命名")
            if key in self.presets.local:
                update = menu.addAction("用当前曲线更新")
                update.setEnabled(self.can_save_curve)
            remove = menu.addAction("删除" if key in self.presets.local else "隐藏内置预设")
        if self.presets.hidden or self.presets.aliases:
            menu.addSeparator()
            restore = menu.addAction("恢复内置预设和名称")
        direct_add = key is None and self.can_save_curve and bool(self.fields["eq", 0].values)
        action = add if direct_add else menu.exec(position)
        menu.deleteLater()
        if not action or (isinstance(key, str) and key not in self.presets.local):
            return
        if action in (add, rename):
            editing = key if action == rename else None
            prompt = "预设名称（最多 16 字）"
            if editing is None:
                prompt += "\n调节后自动保存，应用时更新耳机的手动槽位。"
            name, ok = QInputDialog.getText(self, "重命名" if editing is not None else "添加预设",
                                            prompt, text=names.get(editing, ""))
            if not ok or (isinstance(editing, str) and editing not in self.presets.local):
                return
            # A paired phone may change this list while the input dialog is open.
            names = self.preset_names()
            name = name.strip()
            reserved = {v.casefold() for k, v in self.eq_defaults.items() if k != editing}
            if not name or any(ord(c) < 32 or 127 <= ord(c) < 160 for c in name) or len(
                    name.encode("utf-16-le")) > 32 or name.casefold() in reserved or any(
                    v.casefold() == name.casefold() for k, v in names.items() if k != editing):
                QMessageBox.warning(self, "预设名称", "请填写 1–16 字且不重复的名称。")
                return
            if editing is None:
                key = uuid.uuid4().hex
                self.presets.put(key, name, curve)
                self.rebuild_presets()
                if self.can_save_curve:
                    self.pick_preset(key)
                else:
                    self.info.setText("已保存在电脑，连接耳机后可选择此预设")
                    self.refresh(force=True)
                return
            if editing in self.presets.local:
                self.presets.put(editing, name, self.presets.local[editing]["values"])
            else:
                self.presets.builtin(editing, name)
        elif action == restore:
            if QMessageBox.question(self, "恢复内置预设", "显示全部内置预设并恢复原名？自建预设和耳机 EQ 数值会保留。") != QMessageBox.Yes:
                return
            self.presets.restore()
        elif action == update:
            if QMessageBox.question(self, "更新预设", f"用当前曲线替换「{names[key]}」？") != QMessageBox.Yes:
                return
            if key not in self.presets.local:
                return
            self.presets.put(key, self.presets.local[key]["name"], curve)
            if self.can_save_curve:
                self.pick_preset(key)
            return
        elif key in self.presets.local:
            if QMessageBox.question(self, "删除预设", f"删除「{names[key]}」？") != QMessageBox.Yes:
                return
            self.presets.remove(key)
        else:
            self.presets.builtin(key, self.presets.aliases.get(str(key), ""), hidden=True)
        self.rebuild_presets()
        self.refresh(force=True)

    def preview_eq(self, *_):
        if self.filling_sliders or not self.editing_preset:
            return
        if not any(slider.isSliderDown() for slider in self.bands):
            self.queued_eq = (self.editing_preset, self.last.get("eq"))
            self.eq_timer.start()

    def apply_pending_curve(self):
        # A delayed edit of a named curve must never land in a newly selected hardware slot.
        if self.editing_preset and self.queued_eq == (self.editing_preset, self.bt.reports().get("eq")):
            self.apply_eq()
        else:
            self.eq_display = None
            self.refresh(force=True)

    def apply_eq(self):
        if not self.online or self.moving or self.ending:
            self.save_pending_curve()
            return
        self.eq_timer.stop()
        if self.busy:
            if self.editing_preset:
                self.eq_timer.start()
            return
        values = [slider.value() for slider in self.bands]
        preset = self.bt.get_state().eq_preset
        if self.editing_preset:
            item = self.presets.local.get(self.editing_preset)
            if not item or self.editing_preset != self.presets.active:
                return
            self.pending_preset = self.editing_preset
            self.presets.put(self.editing_preset, item["name"], values)
            preset = EqPreset.MANUAL
        self.submit(self.bt.write_setting, "eq", Sony.set_custom_eq(values[:5], values[5], preset))

    def choose(self, key, pos, value):
        current = self.bt.reports().get(key)
        if not current or pos >= len(current) or current[pos] == value:
            return
        if key == "multipoint" and value == 1:
            answer = QMessageBox.question(self, "关闭双连", "可能断开另一台蓝牙设备，继续关闭双连吗？")
            if answer != QMessageBox.Yes:
                self.refresh(force=True)
                return
        if key == "eq":
            command = Sony.set_eq_preset(Sony.decode_eq_preset(value))
        elif key == "chat":
            command = Sony.set_speak_to_chat_enabled(value == 0)
        elif key == "automatic":
            command = Sony.set_auto_source_switch(bool(value))
        elif key in ("touch", "multipoint"):
            command = setting_command(key, 0, value)
        elif key in ("conversation", "quick"):
            data = bytearray(current)
            data[pos] = value
            command = setting_command(key, *data)
        elif key == "power":
            command = setting_command(key, value, 0)
        elif key == "volume":
            command = setting_command(key, value, 0)
        else:
            command = setting_command(key, value)
        if key == "quality":
            self.submit(self.write_quality, self.bt, command)
        else:
            self.submit(self.bt.write_setting, key, command)

    def update_switch_button(self):
        mac = self.devices.currentData()
        state = self.bt.get_state()
        target = next((d for d in state.connected_devices if d.mac_address == mac and d.is_connected), None)
        locked = self.bt.reports().get("automatic", b"")[:1] == bytes([0])
        allowed = self.online and not (self.busy or self.moving or self.mismatch or locked)
        self.switch_device.setEnabled(allowed and self.devices.count() > 1 and target is not None
                                      and not target.is_playing_audio)
        self.switch_device.setToolTip("请先允许自动切换" if locked else "")

    def switch_audio(self):
        self.update_switch_button()
        if self.switch_device.isEnabled():
            command = Sony.switch_active_audio_device(self.devices.currentData())
            self.submit(self.bt.write_setting, "devices", command)

    def refresh_ldac(self, codec, reports, ready):
        # The quality preference enables negotiation. The listening source decides
        # which codec to use. The backend has a default codec before the first report.
        active = codec == "LDAC"
        if self.ldac_details.isChecked():
            caption = "收起"
        elif self.online and self.phone_codec == "LDAC" and not active:
            caption = "手机已启用"
        elif active:
            caption = "使用中"
        else:
            caption = "查看连接" if codec else "如何开启"
        self.ldac_details.setText(caption if self.ldac_details.isChecked() else caption + "  ›")
        raw = reports.get("quality")
        quality = raw[0] if raw else None
        self.ldac_quality.setVisible(quality == 1 and not active)
        self.ldac_quality.setEnabled(ready)
        self.ldac_check.setEnabled(ready)
        self.ldac_check.setVisible(self.online)
        if not self.online:
            help_text = "连接耳机后可查询实际编码。"
        elif active:
            help_text = "耳机已确认正在使用 LDAC。"
        else:
            status = f"当前使用 {codec}。" if codec else "尚未读取到编码。"
            setup = "先选择「音质优先」。" if quality != 0 else ""
            help_text = (status + setup + "在手机蓝牙设置或支持 LDAC 的电脑音频驱动中开启 LDAC，"
                         "播放音乐后重新检查。")
        if self.online and self.phone_codec and self.phone_codec != "UNKNOWN":
            help_text = f"手机 {self.phone_codec} · 耳机音源 {codec or '待确认'}"
            if self.phone_codec != codec:
                help_text += "。双连时两路编码可不同。"
        elif self.online and self.last_phone_codec:
            help_text = f"耳机音源 {codec or '待确认'} · 手机上次 {self.last_phone_codec}。用手机播放音乐可重新确认。"
        self.ldac_help.setText(help_text)

    def queue_missing_settings(self):
        priority = ["battery", "eq", "devices", "codec", "firmware"]
        reports = self.local.reports()
        order = priority + [key for key in QUERIES if key not in priority and key != "volume"]
        self.refresh_queue = [key for key in order if key not in reports]
        self.discovery = set(self.refresh_queue)
        self.deferred.clear()
        QTimer.singleShot(0, self, self.maintain_connection)

    def refresh_settings(self):
        if not self.online or self.moving or self.mismatch:
            return
        # Only one refresh occupies the work queue at a time. User actions go first.
        first = ["ambient", "eq", "battery", "devices", "codec"]
        self.discovery.clear()
        self.deferred.clear()
        self.refresh_queue = first + [k for k in QUERIES if k not in first and k != "volume"]
        self.next_probe = 0
        self.refresh(force=True)
        self.maintain_connection()

    def reset_control_retry(self):
        self.retry_count = 0
        self.short_loss_at = None
        self.yielded_address = None
        self.output_missing_since = None
        self.last_control_loss = self.local.last_closed_control

    def check_control_loss(self):
        closed = self.local.last_closed_control
        if not closed or closed is self.last_control_loss:
            return
        self.last_control_loss = closed
        address, ended, duration = closed
        if self.peer.online or self.moving or self.reconnect_address != address:
            return
        if duration >= 15:
            self.reset_control_retry()
            return
        if not self.peer.pin:
            return
        # Without the LAN link, both apps may repeatedly open RFCOMM and
        # immediately displace each other. Don't treat a brief handshake as
        # proof of ownership. The phone can keep control until we coordinate.
        if self.short_loss_at is None or ended - self.short_loss_at > 60:
            self.short_loss_at = ended
            self.retry_at = max(self.retry_at, ended + 6)
            self.peer.connection_log("control short session; backing off")
            return
        self.yielded_address = address
        self.reconnect_address = None
        self.output_missing_since = None
        self.peer.connection_log("control yielded after repeated short sessions")
        self.info.setText("设置连接反复断开，已暂停自动接管。可手动连接或等待手机协同。")

    def check_returned_output(self, output):
        # Require a sustained absence, not a transient codec/profile reset.
        now = time.monotonic()
        if not output:
            if self.output_missing_since is None:
                self.output_missing_since = now
            return
        since = self.output_missing_since
        self.output_missing_since = None
        if since is None or now - since < 15 or self.peer.online or self.online:
            return
        if self.address.currentText().strip().upper() != self.yielded_address:
            return
        self.reconnect_address = self.yielded_address
        self.reset_control_retry()
        self.retry_at = now + 3
        self.peer.connection_log("control retry after XM5 output returned")
        self.refresh(force=True)

    def maintain_connection(self):
        if self.ending:
            return
        now = time.monotonic()
        self.check_sync(now)
        self.check_control_loss()
        if self.busy or self.moving or self.mismatch:
            return
        if not self.online:
            if self.peer.online and not self.pc_owner and now >= self.next_probe:
                self.next_probe = now + 8
                self.peer.send("resync")
            elif not self.peer.online and self.reconnect_address and now >= self.retry_at:
                # An inactive output can also mean the user is listening on the phone.
                # Keep trying at the capped backoff instead of waiting forever for PC audio.
                if self.address.currentText().strip().upper() != self.reconnect_address:
                    self.reconnect_address = None
                    return
                self.reconnecting = True
                self.submit(self.load_settings, self.reconnect_address)
            return
        if self.probing or (now < self.next_probe and not self.refresh_queue):
            return
        backend = self.bt
        generation = backend.generation
        reports = backend.reports()
        # The phone already requests the full set on connect. Let that sweep
        # proceed while values are arriving, even when a device update made
        # the codec probe due. Explicit refreshes and user actions still run.
        if backend is self.peer.remote and not self.refresh_queue and now < self.phone_loading_until:
            missing = QUERIES.keys() - reports.keys() - {"volume"}
            if not missing:
                self.phone_loading_until = 0.0
            elif any(now - backend.received.get(key, 0) < 1 for key in reports):
                return
        # Restore missing controls first, then check a single ageing value per tick.
        # Notifications keep these times current during active listening.
        limits = {"ambient": 6 if backend is self.local else 24, "battery": 75, "eq": 20, "devices": 16, "codec": 22,
                  "chat": 60, "dsee": 85, "quality": 85}
        candidates = [key for key in limits if now >= self.probe_after.get(key, 0)
                      and (key not in reports or now - backend.received.get(key, 0) >= limits[key])]
        self.next_probe = now + 2
        if self.refresh_queue:
            key = self.refresh_queue.pop(0)
        elif candidates:
            key = candidates[0]
        else:
            return
        discovering = backend is self.local and key in self.discovery
        self.discovery.discard(key)
        self.probe_after[key] = now + min(30, limits.get(key, 30))
        self.probing = True
        def check():
            if backend is not self.bt or generation != backend.generation or self.moving or self.ending:
                return None
            try:
                if discovering:
                    # The reader publishes each payload as it arrives. Wait for
                    # the wire ACK here, not each payload plus a fixed UI delay.
                    ok, _ = backend.send_command(QUERIES[key])
                elif key in self.deferred and key in backend.reports():
                    ok = True
                else:
                    ok, _ = backend.read_setting(key)
            except OSError:
                ok = False
            return backend, generation, key, ok, discovering
        self.pool.submit(check).add_done_callback(self.probed.emit)

    def probe_finished(self, future):
        self.probing = False
        if self.ending or future.cancelled():
            return
        result = future.result()
        if not result:
            return
        backend, generation, key, ok, discovering = result
        if backend is not self.bt or generation != backend.generation or self.moving:
            return
        if discovering and key not in backend.reports() and key not in self.refresh_queue:
            self.deferred.add(key)
            self.refresh_queue.append(key)
        else:
            self.deferred.discard(key)
        if key == "ambient":
            self.probe_failures = 0 if ok else self.probe_failures + 1
            if not ok:
                if self.probe_failures < 2:
                    self.probe_after[key] = time.monotonic() + 2
                    backend.received.pop(key, None)
                elif backend is self.peer.remote:
                    self.peer.send("resync")
                else:
                    self.local.disconnect()
        self.refresh(force=True)
        if self.refresh_queue:
            # Give the last in-flight payload a brief grace period before
            # checking deferred keys, without delaying the first pass.
            delay = 0 if self.discovery else (120 if discovering else 60)
            QTimer.singleShot(delay, self, self.maintain_connection)

    def refresh(self, force=False):
        self.report_pc()
        self.check_control_loss()
        state = self.bt.get_state()
        online = state.connection_state == "CONNECTED"
        reports = self.bt.reports() if online else {}
        if self.bt is self.local and "ambient" not in reports:
            online = False
        if not force and online == self.online and reports == self.last:
            return
        if online and not self.online:
            self.info.clear()
            self.next_probe = time.monotonic() + 3
        elif self.online and not online and not self.moving and not self.yielded_address:
            if self.reconnect_address and not self.peer.online:
                self.retry_at = max(self.retry_at, time.monotonic() + 1)
                self.info.setText("等待蓝牙恢复，将自动重连")
            elif time.monotonic() - self.quality_started < 45:
                self.info.setText("连接质量切换中，正在等待蓝牙重连")
            elif not self.busy:
                self.info.clear()
        if not online:
            self.save_pending_curve()
            self.refresh_queue.clear()
            self.discovery.clear()
            self.deferred.clear()
            self.probe_failures = 0
        elif reports.get("devices") != self.last.get("devices") and "codec" not in reports:
            self.probe_after.pop("codec", None)
            self.next_probe = 0
        self.online = online
        self.update_sync_status()
        ready = online and not self.busy and not self.moving and not self.mismatch
        battery = f"{state.battery_level}%" if "battery" in reports and 0 <= state.battery_level <= 100 else ""
        if battery and state.is_charging:
            battery += " 充电中"
        status = ("电脑直连   " + battery) if online else "未连接"
        if not online and self.yielded_address and not self.peer.online:
            status = "已暂停自动接管"
        if self.connecting and self.busy:
            status = "正在连接…"
        if online and self.bt is self.peer.remote:
            status = "手机转接   " + battery
        dot = "#5fd38a" if online else "#62626a"
        self.status.setText(f'<span style="color:{dot}">●</span>  {status}')
        self.led.setStyleSheet(f"background:{dot};border-radius:3px")
        self.connection.setText(status)
        self.model_label.setText(state.device_name or "WH-1000XM5")
        self.firmware.setText(state.firmware_version if "firmware" in reports else "—")
        reported_codec = state.codec.value if reports.get("codec") and state.codec.value != "UNKNOWN" else None
        self.codec.setText(reported_codec or "—")
        self.refresh_ldac(reported_codec, reports, ready)
        self.version.setText((f"固件 {state.firmware_version} · " if "firmware" in reports else "") + f"v{__version__}")
        if online:
            parts = ["已连接"]
            if reported_codec:
                parts.append("耳机 " + reported_codec)
            if self.phone_codec and self.phone_codec != "UNKNOWN" and self.phone_codec != reported_codec:
                parts.append("手机 " + self.phone_codec)
            elif not self.phone_codec and self.last_phone_codec:
                parts.append("手机上次 " + self.last_phone_codec)
            self.stage_status.setText("  ·  ".join(parts))
        elif self.yielded_address and not self.peer.online:
            self.stage_status.setText("控制已让位 · 等待手机协同")
        else:
            self.stage_status.setText(status if self.connecting else "未连接 · 点击连接耳机")
        self.stage_status.setEnabled(not self.busy and not self.moving and not self.mismatch)
        self.ambient_options.setVisible("ambient" in reports and state.ambient_sound_mode == MODES["amb"])
        self.configure_chat(self.chat_details.isChecked())
        self.stage.online = online
        self.stage.mode = next((key for key, mode in MODES.items()
                                if "ambient" in reports and state.ambient_sound_mode == mode), "off")
        self.stage.sync()
        self.battery_meter.level = state.battery_level if battery else None
        self.battery_meter.update()
        self.battery_number.setText(str(state.battery_level) if battery else "—")
        if not battery:
            self.estimate.setText("等待耳机电量")
        elif state.is_charging:
            self.estimate.setText("充电中")
        else:
            hours = self.history.remaining_hours(state.battery_level)
            self.estimate.setText(f"预计还可播放约 {hours:.1f} 小时" if hours is not None else "续航数据积累中")
        self.tray.setToolTip("XM5 Connect  ·  " + status)
        for link in (self.tray_link, self.connect_button):
            if self.moving:
                link.setText("交接中…")
            elif self.peer.online:
                link.setText("交给手机" if self.pc_owner else "电脑接管")
            else:
                link.setText("断开连接" if online else "连接耳机")
            link.setEnabled(not self.busy and not self.moving and not self.mismatch)
        self.address.setEnabled((self.mismatch or not self.peer.online) and not online and not self.busy)
        self.reload.setEnabled(ready and not self.refresh_queue)
        self.reload.setText("正在刷新…" if self.refresh_queue else "刷新耳机状态")
        if "ambient" not in reports:
            description = "等待耳机报告" if online else "耳机未连接"
        elif state.ambient_sound_mode == MODES["amb"]:
            description = f"环境声音等级 {state.ambient_sound_level}" + (" · 人声聚焦" if state.focus_on_voice else "")
        elif state.ambient_sound_mode == MODES["nc"]:
            description = "已开启主动降噪"
        else:
            description = "环境声音控制已关闭"
        self.details.setText(description)
        for key, mode in MODES.items():
            for item in (self.mode_buttons[key], self.actions[key]):
                item.setEnabled((ready and "ambient" in reports) or (self.waiting_takeover and not self.busy))
                item.setChecked("ambient" in reports and state.ambient_sound_mode == mode)
        ambient = ready and "ambient" in reports and state.ambient_sound_mode == MODES["amb"]
        self.level.setEnabled(ambient)
        self.focus.setEnabled(ambient)
        if not self.level.isSliderDown():
            self.level.blockSignals(True)
            self.level.setValue(state.ambient_sound_level if "ambient" in reports else 1)
            self.level.blockSignals(False)
            self.level_label.setText(f"环境声音等级 · {self.level.value()}")
        self.focus.setChecked("ambient" in reports and state.focus_on_voice)
        self.guidance_volume.setVisible("volume" in reports)
        quick = reports.get("quick")
        unknown = quick and any(v not in QUICK for v in quick[1:3])
        managed = quick and 7 in quick[1:3]
        self.quick_note.setText("耳机返回了未识别的槽位，已保留原值。" if unknown else "")
        if managed and not unknown:
            self.quick_note.setText("QQ 音乐的服务授权在 Sound Connect 中管理")
        self.quick_note.setVisible(bool(unknown or managed))
        for (key, pos), field in self.fields.items():
            data = reports.get(key, b"")
            raw = data[pos] if len(data) > pos else None
            if isinstance(field, Toggle):
                field.setChecked(raw == field.on_value)
                field.setEnabled(ready and raw in (0, 1))
                field.setToolTip("未读取" if raw is None else "")
                continue
            if isinstance(field, Chips):
                self.can_save_curve = ready and len(data) == 8 and raw in self.eq_defaults
                if self.eq_timer.isActive() and data != self.last.get("eq"):
                    self.save_pending_curve()
                    self.pending_preset = None
                active = self.presets.local.get(self.presets.active)
                matches = (raw == 160 and active and active["values"] == [*state.eq_bands, state.clear_bass])
                if matches or not online or not active or self.pending_preset != self.presets.active:
                    self.pending_preset = None
                self.editing_preset = self.presets.active if matches else self.pending_preset
                field.select(self.editing_preset or raw)
                for button in field.group.buttons():
                    button.setEnabled(ready and raw in self.eq_defaults)
                field.add.setEnabled(bool(self.can_save_curve or self.presets.hidden or self.presets.aliases))
                reported = self.presets.aliases.get(str(raw), self.eq_defaults.get(raw, "未读取"))
                self.eq_label.setText(field.currentText() or reported)
                continue
            idx = field.findData(raw) if raw is not None else -1
            if key == "quick":
                field.model().item(field.findData(7)).setEnabled(False)
            if key == "assistant":
                field.model().item(field.findData(51)).setEnabled(False)
            field.setPlaceholderText(f"未知值 0x{raw:02X}" if raw is not None else "未读取")
            field.setCurrentIndex(idx)
            field.setEnabled(ready and idx >= 0 and not (key == "quick" and bool(unknown or managed))
                             and not (key == "assistant" and raw == 51))
        eq = reports.get("eq", b"")
        editable = ready and len(eq) == 8 and eq[0] in self.eq_defaults
        local = self.presets.local.get(self.editing_preset)
        curve = local["values"] if local else [*state.eq_bands, state.clear_bass]
        self.save_eq.setVisible(bool(eq))
        self.save_eq.setEnabled(editable)
        if local:
            verified = eq[:1] == bytes([160]) and curve == [*state.eq_bands, state.clear_bass]
            self.save_eq.setText("已自动保存" if verified else "已保存 · 重新应用到耳机")
            self.save_eq.setEnabled(editable and not verified)
        elif eq and eq[0] in (161, 162):
            name = self.presets.aliases.get(str(eq[0]), self.eq_defaults[eq[0]])
            self.save_eq.setText(f"保存到「{name}」")
        else:
            self.save_eq.setText("应用到手动")
        displayed = (self.editing_preset, tuple(curve), eq)
        self.filling_sliders = True
        for slider, value in zip(self.bands, curve):
            slider.setEnabled(editable)
            if displayed != self.eq_display and not self.eq_timer.isActive() and not slider.isSliderDown():
                slider.setValue(value if eq else 0)
        self.filling_sliders = False
        if not self.eq_timer.isActive():
            self.eq_display = displayed
        for label, slider in zip(self.band_values, self.bands):
            label.setText(gain_label(slider.value() if len(eq) == 8 else None))
        bass = self.bands[-1].value() if len(eq) == 8 else None
        self.bass_label.setText(f"Clear Bass · {gain_label(bass)}")
        if reports.get("devices") != self.last.get("devices"):
            self.devices.blockSignals(True)
            self.devices.clear()
            active = None
            if "devices" in reports:
                for device in state.connected_devices:
                    if not device.is_connected:
                        continue
                    suffix = "   ·   当前音源" if device.is_playing_audio else ""
                    self.devices.addItem(device.name + suffix, device.mac_address)
                    if device.is_playing_audio:
                        active = device.mac_address
            if self.devices.count():
                self.devices.setCurrentIndex(max(0, self.devices.findData(active)))
            self.devices.blockSignals(False)
        self.update_switch_button()
        self.last = reports


def main():
    app = QApplication(sys.argv)
    app.setApplicationName('XM5 Connect')
    app.setQuitOnLastWindowClosed(False)
    try:
        folder = prepare_profile(Path.home(), Path(QStandardPaths.writableLocation(QStandardPaths.AppLocalDataLocation)))
    except (OSError, sqlite3.Error) as error:
        QMessageBox.critical(None, "XM5 Connect", f"无法准备本地记录，原数据已保留。\n{error}")
        return 1
    lock = QLockFile(str(folder / "xm5.lock"))
    lock.setStaleLockTime(0)
    if not lock.tryLock(0):
        QMessageBox.information(None, "XM5 Connect", "程序已在运行，请从系统托盘打开。")
        return 0
    prefs = QSettings(str(folder / "settings.ini"), QSettings.IniFormat)
    try:
        addresses = list(paired_headphones())
    except OSError as error:
        QMessageBox.warning(None, "蓝牙设备", f"无法读取设备列表，请手动输入地址。\n{error}")
        addresses = []
    window = Window(WindowsRfcommBackend(), prefs, addresses)
    app.aboutToQuit.connect(window.shutdown)
    window.peer.start()
    window.controls.audio.start()
    window.keys.start()
    failed = window.keys.status_dict()["failedSpecs"]
    if failed:
        window.key_info.setText("被占用的快捷键  " + "、".join(failed))
    elif not window.keys.is_active:
        window.key_info.setText("无法注册快捷键")
    else:
        window.key_info.setText("全局快捷键已启用")
    window.show()
    return app.exec()
