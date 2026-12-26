"""Media and shared scenes for the desktop window."""
import json
from datetime import datetime
from pathlib import Path

import psutil
from PySide6.QtCore import Qt, QTimer, QTime
from PySide6.QtWidgets import (QLabel, QPushButton, QSlider, QComboBox, QLineEdit, QCheckBox,
                               QSpinBox, QFormLayout, QHBoxLayout, QFileDialog, QTimeEdit)

from .v2_protocol import AmbientSoundMode, EqPreset, Xm5V2Protocol as Sony
from .studio import DropChoice
from .windows_audio import WindowsAudio


def due_rules(rules, triggers, started, minute):
    result = []
    for rule in rules:
        if not rule.get("enabled", True):
            continue
        trigger = triggers.get(rule["id"], {})
        if (trigger.get("process", "").casefold() in started or
                minute and trigger.get("time") == minute):
            result.append(rule)
    return sorted(result, key=lambda r: (r["priority"], r["id"]))


class DesktopControls:
    def __init__(self, window):
        self.w = window
        self.audio = WindowsAudio(window.incoming.emit)
        self.audio.mac = window.address.currentText().replace(":", "").upper()
        window.address.currentTextChanged.connect(self.change_device)
        self.local = {}
        self.shared = None
        self.bound = False
        self.target = "UNKNOWN"
        self.dragging = None
        self.rules = json.loads(window.prefs.value("sceneCache", "[]"))
        self.triggers = json.loads(window.prefs.value("desktopTriggers", "{}"))
        self.incoming = []
        self.processes = None
        self.last_time = datetime.now().strftime("%Y-%m-%d %H:%M")
        self.media_page()
        self.scenes_page()
        self.populate()
        self.show_media()
        self.timer = QTimer(window, interval=1000)
        self.timer.timeout.connect(self.automate)
        self.timer.start()

    def change_device(self, value):
        self.audio.recovery_cancel.set()
        self.audio.mac = value.replace(":", "").upper()
        self.audio.speech_cancel.set()

    def media_page(self):
        page = self.w.page("媒体与播报")
        box = self.w.card(page, "正在控制")
        self.device = QLabel(objectName="section")
        box.addWidget(self.device)
        self.track = QLabel()
        self.track.setTextFormat(Qt.PlainText)
        self.track.setWordWrap(True)
        box.addWidget(self.track)
        self.lyric = QLabel(objectName="note")
        self.lyric.setTextFormat(Qt.PlainText)
        self.lyric.setWordWrap(True)
        box.addWidget(self.lyric)
        row = QHBoxLayout()
        self.buttons = {}
        for action, name in (("prev","上一首"),("toggle","播放"),("next","下一首")):
            button = QPushButton(name)
            button.clicked.connect(lambda checked, a=action: self.media(a))
            self.buttons[action] = button
            row.addWidget(button)
        box.addLayout(row)
        row = QHBoxLayout()
        row.addWidget(QLabel("媒体音量"))
        self.volume = QSlider(Qt.Horizontal)
        self.volume.setRange(0,100)
        self.vol_label = QLabel()
        self.volume.sliderPressed.connect(self.drag_begin)
        self.volume.sliderReleased.connect(self.drag_end)
        self.volume.valueChanged.connect(self.volume_changed)
        row.addWidget(self.volume,1)
        row.addWidget(self.vol_label)
        box.addLayout(row)
        box = self.w.card(page, "手机通知")
        self.route = QLabel(objectName="note")
        self.route.setWordWrap(True)
        box.addWidget(self.route)
        self.test = QPushButton("在耳机中试听电脑语音")
        self.test.clicked.connect(self.preview)
        box.addWidget(self.test)

    def preview(self):
        import uuid
        if self.local.get("output") and not self.audio.speaking:
            if self.bound and self.shared["active"] == "PC":
                self.w.peer.send("testNotice")
                return
            self.audio.allowed = True
            self.audio.announce(str(uuid.uuid4()), "耳机协同播报测试。")

    def drag_begin(self):
        self.dragging = self.target

    def drag_end(self):
        if self.target == self.dragging:
            self.media("volume",self.volume.value())
        self.dragging = None
        self.show_media()

    def volume_changed(self, value):
        self.vol_label.setText(f"{value}%")
        if self.dragging is None:
            self.media("volume",value)

    def media(self, action, value=-1):
        if self.bound and self.shared and self.target in ("PHONE","PC"):
            if not self.w.peer.send("media", action=action, target=self.target, value=value):
                self.w.info.setText("协同中断，已取消操作")
        elif not self.bound and self.local.get("output") and self.target == "PC":
            self.audio.command(action, value)

    def show_media(self):
        state = (self.shared or {}) if self.bound else self.local
        target = state.get("target", "UNKNOWN") if self.bound else ("PC" if state.get("output") else "UNKNOWN")
        if self.dragging is not None and self.dragging != target:
            self.dragging = "CANCELLED"
        self.target = target
        valid = target in ("PHONE", "PC")
        self.device.setText({"PHONE":"Android 手机","PC":"Windows 电脑"}.get(target,"等待确认 XM5 音源"))
        self.track.setText(state.get("title") or ("播放器未提供曲目信息" if valid else ""))
        self.lyric.setText(state.get("lyric",""))
        self.lyric.setVisible(bool(self.lyric.text()))
        self.buttons["toggle"].setText("暂停" if state.get("playing") else "播放")
        for widget in (*self.buttons.values(),self.volume):
            widget.setEnabled(valid)
        if self.dragging is None or self.dragging == "CANCELLED":
            self.volume.blockSignals(True)
            self.volume.setValue(state.get("volume",0))
            self.volume.blockSignals(False)
            self.vol_label.setText(f"{self.volume.value()}%" if valid else "—")
        active = state.get("active")
        self.route.setText({"PC":"电脑播报时，仅将识别到的音乐播放器临时调至原音量的 20%，结束后恢复。",
                            "PHONE":"手机正在播放，由手机朗读。",
                            "IDLE":"两端空闲，默认由手机朗读。"}.get(active,"协同未就绪或音源未知，电脑不接收播报。"))
        output = self.local.get("output",False)
        self.test.setEnabled(output and active not in ("PHONE","UNKNOWN"))
        if not self.audio.speaking or active in ("PHONE", "UNKNOWN") or not output:
            self.audio.allowed = bool(output and active == "PC")
            if not self.audio.allowed:
                self.audio.speech_cancel.set()

    def network(self, op, msg):
        if op in ("ready","offline","mismatch"):
            self.bound = False
            self.shared = None
            self.incoming.clear()
            self.audio.allowed = False
            self.audio.speech_cancel.set()
            self.show_media()
            self.update_actions()
        elif op == "localAudio":
            self.local = msg
            if self.w.peer.online and not self.w.mismatch:
                self.w.peer.send("pcAudio", **{k: v for k, v in msg.items() if k != "track"})
            self.show_media()
        elif op == "mediaState":
            self.bound = True
            self.shared = msg
            self.show_media()
            self.update_actions()
        elif op == "mediaCommand" and self.bound and self.target == "PC":
            self.audio.command(msg.get("action"),msg.get("value"))
        elif op == "announce":
            if self.bound and self.shared.get("active") == "PC" and self.local.get("output"):
                if self.audio.announce(msg["id"], msg["text"][:500]):
                    self.w.peer.send("noticeStatus", id=msg["id"], status="queued")
                    return
            if self.bound:
                self.w.peer.send("noticeStatus", id=msg["id"], status="failed")
                self.w.info.setText("未能排入播报，请检查耳机音源和播报队列")
        elif op == "speechResult" and self.bound:
            self.w.peer.send("noticeStatus", id=msg["id"], status="done" if msg["success"] else "failed")
        elif op in ("audioError","speechDone"):
            self.w.info.setText(msg)
        elif op == "scenesBegin":
            self.incoming.clear()
        elif op == "scene":
            self.incoming.append(msg)
        elif op == "scenesEnd":
            self.rules = list(self.incoming)
            self.w.prefs.setValue("sceneCache",json.dumps(self.rules,ensure_ascii=False))
            self.populate()

    def scenes_page(self):
        page = self.w.page("场景与自动化")
        row = QHBoxLayout()
        self.scene = DropChoice()
        self.scene.currentIndexChanged.connect(self.select)
        row.addWidget(self.scene,1)
        self.up = QPushButton("上移")
        self.down = QPushButton("下移")
        self.up.clicked.connect(lambda: self.move(-1))
        self.down.clicked.connect(lambda: self.move(1))
        row.addWidget(self.up)
        row.addWidget(self.down)
        page.addLayout(row)
        box = self.w.card(page,"共享场景")
        form = QFormLayout()
        self.name = QLineEdit()
        self.name.setMaxLength(48)
        self.scene_enabled = QCheckBox("自动触发")
        title = QHBoxLayout()
        title.addWidget(self.name, 1)
        title.addWidget(self.scene_enabled)
        form.addRow("名称", title)
        self.mode = DropChoice()
        for label, mode in zip(("降噪","环境声","关闭"),AmbientSoundMode):
            self.mode.addItem(label,mode.value)
        self.level = QSpinBox()
        self.level.setRange(1,20)
        self.focus = QCheckBox("人声聚焦")
        params = QHBoxLayout()
        for w in (self.mode, self.level):
            params.addWidget(w)
        form.addRow("环境声控制", params)
        form.addRow("", self.focus)
        self.mode.currentIndexChanged.connect(self.update_mode)
        self.eq = DropChoice()
        self.eq.setMinimumContentsLength(8)
        self.eq.setSizeAdjustPolicy(QComboBox.AdjustToMinimumContentsLengthWithIcon)
        form.addRow("均衡器",self.eq)
        self.chat = DropChoice()
        self.chat.addItems(["保持不变","开启","关闭"])
        form.addRow("智能免摘",self.chat)
        box.addLayout(form)
        row = QHBoxLayout()
        self.save = QPushButton("同步到手机")
        self.save.clicked.connect(self.save_scene)
        self.apply = QPushButton("应用已保存场景",objectName="primary")
        self.apply.clicked.connect(self.manual)
        row.addWidget(self.save)
        row.addWidget(self.apply)
        box.addLayout(row)
        box = self.w.card(page,"仅在这台电脑上自动触发")
        row = QHBoxLayout()
        self.process = QLineEdit()
        self.process.setPlaceholderText("应用文件名，例如 game.exe")
        choose = QPushButton("选择应用")
        choose.clicked.connect(self.pick)
        row.addWidget(self.process)
        row.addWidget(choose)
        box.addLayout(row)
        row = QHBoxLayout()
        self.daily = QCheckBox("每天")
        self.clock = QTimeEdit()
        self.clock.setDisplayFormat("HH:mm")
        self.daily.toggled.connect(self.clock.setEnabled)
        self.trigger_save = QPushButton("保存本机条件")
        self.trigger_save.clicked.connect(self.save_triggers)
        row.addWidget(self.daily)
        row.addWidget(self.clock)
        row.addStretch()
        row.addWidget(self.trigger_save)
        box.addLayout(row)
        tip = QLabel("应用启动或到达指定时间时触发。仅同时触发时优先执行列表靠前的场景。",objectName="note")
        tip.setWordWrap(True)
        box.addWidget(tip)

    def pick(self):
        path,_ = QFileDialog.getOpenFileName(self.w,"选择应用","","应用程序 (*.exe)")
        if path:
            self.process.setText(Path(path).name)

    def populate(self):
        selected = self.scene.currentData()
        keep_draft = False
        if selected == "":
            old_ids = {self.scene.itemData(i) for i in range(self.scene.count())}
            title = self.name.text().strip()
            if not title:
                selected = None
            else:
                created = next((rule for rule in self.rules
                                if rule["id"] not in old_ids and rule["name"] == title), None)
                if created:
                    selected = created["id"]
                else:
                    keep_draft = True
        self.scene.blockSignals(True)
        self.scene.clear()
        for n, rule in enumerate(self.rules,1):
            self.scene.addItem(f"{n}   {rule['name']}",rule["id"])
        self.scene.addItem("＋ 新建场景","")
        self.scene.setCurrentIndex(max(0,self.scene.findData(selected)))
        self.scene.blockSignals(False)
        if keep_draft:
            self.update_actions()
        else:
            self.select()

    def update_mode(self):
        ambient = self.mode.currentData() == AmbientSoundMode.AMBIENT_SOUND.value
        self.level.setEnabled(ambient)
        self.focus.setEnabled(ambient)

    def refresh_presets(self, selected=None):
        if selected is None:
            selected = self.eq.currentData()
        library = self.w.presets
        self.eq.clear()
        for preset in EqPreset:
            code = Sony.encode_eq_preset(preset)
            if code not in library.hidden or selected == preset.value:
                name = library.aliases.get(str(code), self.w.eq_defaults[code])
                self.eq.addItem(name, preset.value)
        for key, entry in library.local.items():
            self.eq.addItem(entry["name"], key)
        if selected and self.eq.findData(selected) < 0:
            self.eq.addItem("预设不可用 · 请重选", selected)
            self.eq.model().item(self.eq.count() - 1).setEnabled(False)
        if selected:
            self.eq.setCurrentIndex(self.eq.findData(selected))
        elif self.eq.findData(EqPreset.MANUAL.value) >= 0:
            self.eq.setCurrentIndex(self.eq.findData(EqPreset.MANUAL.value))

    def select(self):
        index = self.scene.currentIndex()
        rule = self.rules[index] if 0 <= index < len(self.rules) else {}
        self.name.setText(rule.get("name",""))
        self.mode.setCurrentIndex(self.mode.findData(rule.get("mode","NOISE_CANCELING")))
        self.scene_enabled.setChecked(rule.get("enabled", True))
        self.update_mode()
        self.refresh_presets(rule.get("eq", ""))
        self.level.setValue(rule.get("level",12))
        self.focus.setChecked(rule.get("focus",False))
        self.chat.setCurrentIndex([None,True,False].index(rule.get("chat")))
        local = self.triggers.get(rule.get("id"),{})
        self.process.setText(local.get("process",""))
        self.daily.setChecked(bool(local.get("time")))
        self.clock.setEnabled(self.daily.isChecked())
        self.clock.setTime(QTime.fromString(local.get("time") or "09:00","HH:mm"))
        self.update_actions()

    def update_actions(self):
        saved = bool(self.scene.currentData())
        self.apply.setEnabled(saved)
        self.trigger_save.setEnabled(saved)
        self.save.setEnabled(self.bound)
        self.up.setEnabled(self.bound and saved and self.scene.currentIndex()>0)
        self.down.setEnabled(self.bound and saved and self.scene.currentIndex()<len(self.rules)-1)

    def move(self, step):
        self.w.peer.send("sceneMove",id=self.scene.currentData(),step=step)

    def eq_available(self, key):
        return key in self.w.presets.local or any(item.value == key for item in EqPreset)

    def save_scene(self):
        if not self.eq_available(self.eq.currentData()):
            self.w.info.setText("场景的 EQ 预设不可用，请重新选择")
            return
        name = self.name.text().strip()
        if not name:
            self.w.info.setText("请填写场景名称")
            return
        sent = self.w.peer.send(
            "sceneSave", id=self.scene.currentData(), name=name, enabled=self.scene_enabled.isChecked(),
            mode=self.mode.currentData(), level=self.level.value(), focus=self.focus.isChecked(),
            eq=self.eq.currentData(), chat=[None, True, False][self.chat.currentIndex()]
        )
        if not sent:
            self.w.info.setText("手机未连接，场景未同步")

    def save_triggers(self):
        process = self.process.text().strip()
        if process and (not process.lower().endswith(".exe") or Path(process).name != process):
            self.w.info.setText("请选择应用或填写 .exe 文件名")
            return
        self.triggers[self.scene.currentData()] = dict(process=process,
            time=self.clock.time().toString("HH:mm") if self.daily.isChecked() else "")
        self.w.prefs.setValue("desktopTriggers",json.dumps(self.triggers,ensure_ascii=False))
        self.processes = None
        self.w.info.setText("本机自动触发条件已保存")

    def automate(self):
        if not self.triggers:
            return
        started = set()
        if any(t.get("process") for t in self.triggers.values()):
            current = {(p.pid,p.info["name"].casefold()) for p in psutil.process_iter(["name"]) if p.info["name"]}
            if self.processes is not None:
                started = {name for pid,name in current-self.processes}
            self.processes = current
        now = datetime.now().strftime("%Y-%m-%d %H:%M")
        minute = now[-5:] if self.last_time != now else ""
        self.last_time = now
        matches = due_rules(self.rules,self.triggers,started,minute)
        if matches:
            self.run_rule(matches[0],True)

    def manual(self):
        self.run_rule(self.rules[self.scene.currentIndex()],False)

    def run_rule(self, rule, auto):
        if not self.w.online or self.w.busy or self.w.moving:
            self.w.info.setText("耳机未就绪，未执行场景")
            return
        key = rule.get("eq")
        if not self.eq_available(key):
            self.w.info.setText("场景的 EQ 预设不可用，未执行场景")
            return
        if self.bound:
            if not self.w.peer.send("sceneRun", id=rule["id"], auto=auto):
                self.w.info.setText("未能将场景发送到手机")
        elif self.w.bt is self.w.local:
            item = self.w.presets.local.get(key)
            if item:
                curve = item["values"]
                command = Sony.set_custom_eq(curve[:5], curve[5])
            else:
                command = Sony.set_eq_preset(EqPreset(key))
            self.w.save_pending_curve()
            self.w.presets.select(key if item else None)
            self.w.submit(self.apply_local, rule, command)

    def apply_local(self, rule, command):
        bt = self.w.local
        ok, message = bt.set_ambient_sound(AmbientSoundMode(rule["mode"]),rule["level"],rule["focus"])
        if not ok:
            return False,message
        ok, message = bt.write_setting("eq", command)
        if ok and rule.get("chat") is not None:
            ok,message = bt.write_setting("chat",Sony.set_speak_to_chat_enabled(rule["chat"]))
        return ok,message
