"""Regression tests for the native UI. No real Bluetooth or Windows settings."""
import os
import queue
import tempfile
import time
import unittest
from unittest.mock import Mock, patch

os.environ.setdefault("QT_QPA_PLATFORM", "offscreen")
from PySide6.QtCore import QSettings, QTimer
from PySide6.QtWidgets import QApplication, QMessageBox, QSystemTrayIcon

from xm5_desktop.window import Window, WindowsRfcommBackend
from xm5_desktop.v2_protocol import V2FrameCodec, V2Frame, DATA_TYPE_ACK


class NativeWindowTests(unittest.TestCase):
    @classmethod
    def setUpClass(cls):
        cls.app = QApplication.instance() or QApplication([])
        cls.app.setQuitOnLastWindowClosed(False)

    def setUp(self):
        folder = tempfile.TemporaryDirectory()
        self.addCleanup(folder.cleanup)
        self.path = folder.name + "/prefs.ini"
        self.bt = WindowsRfcommBackend()
        self.window = Window(self.bt, QSettings(self.path, QSettings.IniFormat), ["AA:BB:CC:DD:EE:FF"])
        self.addCleanup(self.window.shutdown)
        self.window.show()
        self.app.processEvents()

    def test_offline_after_lost_authorization_keeps_repair_available(self):
        window = self.window
        window.peer.pin = "a" * 64
        window.peer.host = "192.168.10.21"
        window.peer.authorization_lost = True
        window.network_event("reauthorize", "")
        window.network_event("offline", "")
        self.assertTrue(window.pair_button.isEnabled())
        self.assertEqual(window.pair_button.text(), "重新核对")
        window.pair_button.click()
        self.assertTrue(window.peer.repair)
        self.assertTrue(window.peer.pairing)
        window.cancel_pair()
        self.assertTrue(window.peer.authorization_lost)
        self.assertEqual(window.peer.pin, "a" * 64)

    def wait(self):
        deadline = time.monotonic() + 4
        while self.window.busy and time.monotonic() < deadline:
            self.app.processEvents()
            time.sleep(.005)
        self.assertFalse(self.window.busy)
        self.window.refresh(force=True)

    def drop_offline_link(self, duration, *, verified=True):
        w = self.window
        address = w.address.currentText().strip().upper()
        self.bt._address = address
        self.bt._sock = Mock()
        self.bt._control_opened_at = time.monotonic() - duration
        self.bt._state.connection_state = "CONNECTED"
        if verified:
            self.bt._reports["ambient"] = bytes.fromhex("010100010c")
        w.refresh(force=True)
        self.bt.disconnect()
        w.refresh()

    def test_two_short_sessions_yield_even_if_the_second_handshake_never_finished(self):
        w = self.window
        w.peer.pin = "a" * 64
        address = w.reconnect_address = w.address.currentText()
        self.drop_offline_link(1)
        self.assertGreater(w.retry_at, time.monotonic() + 4)
        w.refresh(force=True)
        self.assertIsNone(w.yielded_address)
        self.drop_offline_link(.2, verified=False)
        self.assertEqual(w.yielded_address, address)
        self.assertIsNone(w.reconnect_address)
        with patch.object(w, "submit") as submit:
            w.retry_at = 0
            w.maintain_connection()
            submit.assert_not_called()
            w.toggle_link()
            submit.assert_called_once_with(w.load_settings, address)
        self.assertIsNone(w.yielded_address)

    def test_stable_link_resets_short_loss_and_only_new_output_session_resumes(self):
        w = self.window
        w.peer.pin = "b" * 64
        address = w.reconnect_address = w.address.currentText()
        self.drop_offline_link(1)
        self.drop_offline_link(16)
        self.drop_offline_link(1)
        self.assertIsNone(w.yielded_address)
        self.drop_offline_link(1)
        w.check_returned_output(False)
        w.check_returned_output(True)
        self.assertEqual(w.yielded_address, address)
        w.check_returned_output(False)
        w.output_missing_since -= 16
        w.check_returned_output(True)
        self.assertEqual(w.reconnect_address, address)
        self.assertIsNone(w.yielded_address)

    def test_pure_dial_failures_do_not_yield_and_phone_sync_clears_pause(self):
        w = self.window
        w.peer.pin = "c" * 64
        address = w.reconnect_address = w.address.currentText()
        for _ in range(3):
            self.bt.disconnect()
            w.refresh(force=True)
        self.assertIsNone(w.short_loss_at)
        self.drop_offline_link(1)
        self.drop_offline_link(1)
        self.assertEqual(w.yielded_address, address)
        w.peer.online = True
        try:
            w.network_event("phone", {})
            self.assertIsNone(w.yielded_address)
            self.assertIs(w.bt, w.peer.remote)
        finally:
            w.peer.online = False

    def test_audio_diagnostics_do_not_enter_media_or_sync(self):
        w = self.window
        with patch.object(w.peer, "connection_log") as log, patch.object(w.peer, "send") as send:
            w.network_event("audioLog", "audio master 30% -> 32%")
            log.assert_called_once_with("audio master 30% -> 32%")
            send.assert_not_called()

    def test_unsent_delta_is_retried_and_phone_can_request_snapshot(self):
        w = self.window
        w.pc_owner = w.peer.online = True
        w.peer.ws = Mock()
        self.bt._state.connection_state = "CONNECTED"
        self.bt._reports = {"ambient": bytes.fromhex("010100010c")}
        try:
            with patch.object(w.peer, "send", side_effect=[False, True, True]) as send:
                w.report_pc()
                self.assertFalse(w.shared)
                w.report_pc()
                self.assertEqual(w.shared, self.bt.reports())
                w.report_pc()
                self.assertEqual(send.call_count, 2)
                w.network_event("stateResult", (None, {"seq": 0, "resend": True}))
                self.assertEqual(send.call_count, 2)
                w.network_event("stateResult", (w.peer.ws, {"seq": 0, "resend": True}))
                self.assertEqual(send.call_count, 3)
        finally:
            w.peer.ws = None
            w.pc_owner = w.peer.online = False

    def test_ready_reports_real_readback_and_only_checks_the_authorized_socket(self):
        w = self.window
        w.peer.online = w.peer.checks_enabled = True
        w.peer.ws = Mock()
        try:
            with patch.object(w.peer, "send", return_value=True) as send, patch.object(w.pool, "submit") as submit:
                w.check_sync(time.monotonic())
                submit.assert_not_called()
                send.assert_not_called()
                for state, verified, pending in (("CONNECTING", False, True), ("CONNECTED", False, True),
                                                  ("CONNECTED", True, False), ("DISCONNECTED", False, False)):
                    self.bt._state.connection_state = state
                    self.bt._reports = {"ambient": bytes.fromhex("010100010c")} if verified else {}
                    w.network_event("ready", (w.peer.ws, "192.168.10.21"))
                    sync = [c for c in send.call_args_list if c.args[0] == "sync"][-1]
                    self.assertEqual(sync.kwargs["direct"], verified)
                    self.assertEqual(sync.kwargs["connecting"], pending)
                old = w.peer.ws
                w.peer.ws = Mock()
                w.check_sync(time.monotonic() + 30)
                submit.assert_not_called()
                w.network_event("release", (old, {}))
                w.network_event("snapshot", (old, {}))
                self.assertFalse(w.moving or w.pc_owner)
                submit.assert_not_called()
        finally:
            w.peer.ws = None
            w.peer.online = False

    def test_phone_reconnects_without_releasing_verified_pc(self):
        w = self.window
        w.peer.online = True
        w.peer.ws = Mock()
        self.bt._state.connection_state = "CONNECTED"
        self.bt._reports = {"ambient": bytes.fromhex("010100010c")}
        try:
            with patch.object(w.peer, "send", return_value=True) as send, patch.object(self.bt, "disconnect") as close:
                for _ in range(30):
                    w.network_event("ready", (w.peer.ws, "192.168.10.21"))
                    w.network_event("snapshot", (w.peer.ws, {}))
                    self.assertTrue(w.pc_owner)
                    self.assertIs(w.bt, self.bt)
                    w.network_event("offline", "")
                close.assert_not_called()
                self.assertEqual(sum(c.args[0] == "frame" for c in send.call_args_list), 30)
                self.assertFalse(any(c.args[0] == "wantPhone" for c in send.call_args_list))
        finally:
            w.peer.ws = None
            w.peer.online = False

    def test_phone_confirmation_cancels_socket_even_if_connect_returns_late(self):
        w = self.window
        w.peer.online = True
        w.peer.ws = Mock()
        try:
            with patch("xm5_desktop.bt_client.socket.socket") as opening:
                sock = opening.return_value
                sock.connect.side_effect = lambda _: w.network_event("phone", (w.peer.ws, {}))
                ok, _ = self.bt.connect("AA:BB:CC:DD:EE:FF", channel=9, essentials_only=True)
                self.assertFalse(ok)
                sock.close.assert_called()
                self.assertIsNone(self.bt._sock)
                self.assertIs(w.bt, w.peer.remote)
                self.assertEqual(self.bt.get_state().connection_state, "DISCONNECTED")
        finally:
            w.peer.ws = None
            w.peer.online = False

    def test_phone_initial_readback_suppresses_only_background_probes(self):
        w = self.window
        w.peer.online = True
        remote = w.peer.remote
        remote._state.connection_state = "CONNECTED"
        remote._reports = {"ambient": bytes.fromhex("010100010c")}
        remote.received["ambient"] = time.monotonic()
        try:
            w.network_event("phone", {})
            with patch.object(w.pool, "submit") as submit:
                w.next_probe = 0
                w.maintain_connection()
                submit.assert_not_called()
                w.refresh_queue = ["eq"]
                w.maintain_connection()
                self.assertEqual(submit.call_count, 1)
                w.probing = False
                w.next_probe = 0
                remote.received["ambient"] -= 2
                w.maintain_connection()
                self.assertEqual(submit.call_count, 2)
                w.probing = False
                w.next_probe = 0
                remote.received["ambient"] = time.monotonic()
                w.phone_loading_until = time.monotonic() - 1
                w.maintain_connection()
                self.assertEqual(submit.call_count, 3)
        finally:
            w.peer.online = False

    def test_handoff_confirmation_unlocks_controls(self):
        w = self.window
        w.peer.online = True
        for op in ("phone", "idle", "snapshot"):
            w.moving = True
            with patch.object(w, "report_pc"):
                w.network_event(op, {})
            self.assertFalse(w.moving)
        w.peer.online = False

    def test_quality_change_notifies_before_write_and_preserves_offline_retry(self):
        w = self.window
        w.peer.ws = Mock()
        w.pc_owner = w.peer.online = True
        calls = []
        try:
            def write(key, command):
                calls.append((key, command.payload))
                self.bt.disconnect()
                return False, "disconnected before readback"

            def send(op, **fields):
                calls.append(op)
                return True

            with patch.object(w.peer, "send", side_effect=send), \
                    patch.object(self.bt, "write_setting", side_effect=write), \
                    patch.object(w.controls.audio, "quality_changing") as recover:
                self.bt._state.connection_state = "CONNECTED"
                frame = V2Frame(12, 0, b"\xe8\x00\x01")
                self.assertFalse(w.handle_remote(frame, w.peer.ws)[0])
                w.report_pc()
                self.assertEqual(calls, ["qualityChanging", ("quality", frame.payload), "pcLost"])
                recover.assert_called_once()
                w.peer.online = False
                w.network_event("offline", "")
                self.assertEqual(w.reconnect_address, "AA:BB:CC:DD:EE:FF")
                self.assertGreater(w.retry_at, time.monotonic())
                with patch.object(w, "submit") as submit:
                    w.maintain_connection()
                    submit.assert_not_called()
                    w.retry_at = 0
                    w.maintain_connection()
                    submit.assert_called_once_with(w.load_settings, w.reconnect_address)
        finally:
            w.peer.ws = None
            w.pc_owner = w.peer.online = False

    def test_only_current_phone_can_schedule_audio_recovery(self):
        w = self.window
        w.peer.online = True
        w.peer.ws = Mock()
        try:
            w.network_event("phone", (w.peer.ws, {}))
            with patch.object(w.controls.audio, "quality_changing") as recover:
                w.network_event("qualityChanging", (Mock(), {}))
                recover.assert_not_called()
                w.network_event("qualityChanging", (w.peer.ws, {}))
                w.network_event("qualityChanging", (w.peer.ws, {}))
                recover.assert_called_once()
            w.moving = True
            w.after_move(Mock(result=Mock(return_value=(w.peer.ws, "restoreFailed", ""))))
            self.assertFalse(w.moving)
        finally:
            w.peer.ws = None
            w.peer.online = False

    def test_named_eq_edits_only_the_manual_slot_and_survives_fast_switch(self):
        w = self.window
        key = "a" * 32
        w.presets.put(key, "日常", [-3, 1, 3, 2, 3, 1])
        w.presets.select(key)
        w.rebuild_presets()
        w.bt = w.peer.remote

        def receive(payload):
            w.bt.receive(V2Frame(12, 0, bytes.fromhex(payload)))

        def write_eq(name, command):
            self.assertEqual(name, "eq")
            receive("5700" + command.payload[2:].hex())
            return True, ""

        receive("67170101000101")
        receive("5700a0060b070b0d0c0d")
        w.refresh(force=True)
        self.assertEqual(w.editing_preset, key)
        self.assertTrue(w.bands[0].isEnabled())
        with patch.object(w.bt, "write_setting", side_effect=write_eq) as write:
            w.bands[0].setValue(-4)
            w.bands[5].setValue(0)
            self.assertTrue(w.eq_timer.isActive())
            w.apply_pending_curve()
            self.wait()
            self.assertEqual(write.call_args.args[1].payload.hex(), "5800a0060a060b0d0c0d")
            self.assertEqual(w.presets.local[key]["values"], [-4, 1, 3, 2, 3, 0])
            self.assertEqual(w.editing_preset, key)
            w.bands[0].setValue(2)
            receive("5700a1060b070b0d0c0d")
            w.refresh(force=True)
            self.assertIsNone(w.editing_preset)
            self.assertFalse(w.eq_timer.isActive())
            w.apply_pending_curve()
            self.assertEqual(w.presets.local[key]["values"][0], 2)
            self.assertEqual(w.bands[0].value(), -3)
            self.assertEqual(write.call_count, 1)

    def test_shared_scene_applies_exact_curve_or_skips_deleted_preset(self):
        w = self.window
        key = "b" * 32
        w.presets.put(key, "初始", [1, 2, 3, 4, 5, -1])
        w.rebuild_presets()
        rule = dict(id="office", name="办公室", mode="NOISE_CANCELING", level=1, focus=False,
                    eq=key, priority=1, chat=None)
        w.controls.rules = [rule]
        w.controls.populate()
        w.presets.put(key, "新名字", [-1, 2, 3, 4, 5, -2])
        w.rebuild_presets()
        self.assertEqual(w.controls.eq.currentText(), "新名字")
        w.online = True
        with patch.object(w, "submit") as submit:
            w.controls.run_rule(rule, False)
            self.assertEqual(submit.call_args.args[-1].payload.hex(), "5800a00608090c0d0e0f")
            self.assertEqual(w.presets.active, key)
            w.presets.remove(key)
            w.rebuild_presets()
            w.controls.run_rule(rule, True)
            self.assertEqual(submit.call_count, 1)
            self.assertIn("不可用", w.controls.eq.currentText())

    def test_add_eq_from_hardware_slot_and_keep_uncommitted_source_choice(self):
        w = self.window
        w.bt = w.peer.remote
        w.bt.receive(V2Frame(12, 0, bytes.fromhex("67170101000101")))
        w.bt.receive(V2Frame(12, 0, bytes.fromhex("5700a1060b070b0d0c0d")))
        packet = bytearray.fromhex("370202")
        for slot, name in enumerate((b"mobile", b"notebook"), 1):
            packet.extend(f"12:34:56:78:90:0{slot}".encode("ascii"))
            packet.extend([slot, 0, 0, 0, len(name)])
            packet.extend(name)
        packet.append(2)
        w.bt.receive(V2Frame(14, 0, bytes(packet)))
        w.bt.receive(V2Frame(14, 0, bytes.fromhex("370101")))
        w.refresh(force=True)
        self.assertEqual(w.devices.currentIndex(), 1)
        self.assertFalse(w.switch_device.isEnabled())
        w.devices.setCurrentIndex(0)
        self.assertTrue(w.switch_device.isEnabled())
        w.refresh(force=True)
        self.assertEqual(w.devices.currentIndex(), 0)
        with patch("xm5_desktop.window.QInputDialog.getText", return_value=("爵士", True)), \
                patch.object(w, "submit") as submit:
            w.fields["eq", 0].add.click()
            self.assertEqual(submit.call_args.args[-1].payload.hex(), "5800a0060b070b0d0c0d")
            self.assertEqual(w.eq_label.text(), "爵士")
            self.assertTrue(w.bands[0].isEnabled())
            self.assertEqual(w.presets.local[w.editing_preset]["values"], [-3, 1, 3, 2, 3, 1])

    def test_no_demo_data_and_close_preference(self):
        w = self.window
        self.assertFalse(w.mode_buttons["nc"].isEnabled())
        self.assertNotIn("%", w.status.text())
        self.assertEqual(w.fields["eq", 0].currentIndex(), -1)
        def choose_tray():
            dialog = self.app.activeModalWidget()
            next(b for b in dialog.buttons() if b.text() == "收至托盘").click()

        with patch.object(QSystemTrayIcon, "isSystemTrayAvailable", return_value=True):
            QTimer.singleShot(0, choose_tray)
            w.close()
            self.assertFalse(w.isVisible())
            self.assertEqual(QSettings(self.path, QSettings.IniFormat).value("close"), "tray")
            w.restore()
            self.assertTrue(w.isVisible())
            w.behavior.setCurrentIndex(w.behavior.findData("quit"))
            with patch.object(QApplication, "quit") as quit_app:
                w.close()
                quit_app.assert_called_once()
            self.assertFalse(w.timer.isActive())
            self.assertFalse(w.tray.isVisible())
            self.assertEqual(QSettings(self.path, QSettings.IniFormat).value("close"), "quit")

    def test_tray_activates_after_popup_and_preserves_maximized_state(self):
        window = self.window
        window.showMaximized()
        window.hide()
        window.tray_click(QSystemTrayIcon.Trigger)
        self.app.processEvents()
        self.assertTrue(window.isVisible())
        self.assertTrue(window.isMaximized())
        window.showMinimized()
        window.menu.actions()[0].trigger()
        self.app.processEvents()
        self.assertFalse(window.isMinimized())
        self.assertTrue(window.isMaximized())
        window.hide()
        window.tray_click(QSystemTrayIcon.DoubleClick)
        self.app.processEvents()
        self.assertTrue(window.isVisible())

    def test_tray_shortcuts_eq_and_unsupported_settings(self):
        replies = queue.Queue()
        settings = {0x6617:"010100010c", 0x5600:"a10608040a0f0e0c", 0xf60d:"020707",
                    0xd6d1:"0000", 0xfa0c:"0001", 0x2200:"3400", 0xe601:"01", 0xe600:"01"}
        writes = []

        def send(wire):
            frame = V2FrameCodec.decode_single(wire).frame
            if frame.data_type == DATA_TYPE_ACK:
                return
            packet = frame.payload
            cmd = int.from_bytes(packet[:2], "big")
            response = V2FrameCodec.encode(V2FrameCodec.build_ack(frame.seq_num))
            if cmd - 512 in settings:
                settings[cmd - 512] = packet[2:].hex()
                writes.append(packet.hex())
            elif cmd in settings:
                data = (cmd + 256).to_bytes(2, "big") + bytes.fromhex(settings[cmd])
                response += V2FrameCodec.encode(V2Frame(frame.data_type, 0, data))
            replies.put(response)

        sock = Mock()
        sock.sendall.side_effect = send
        sock.recv.side_effect = lambda _: replies.get(timeout=5)
        sock.close.side_effect = lambda: replies.put(b"")
        w = self.window
        with patch.object(self.bt, "_sony_channel", return_value=9), patch("socket.socket", return_value=sock):
            w.connect_button.click()
            self.wait()
        self.assertTrue(w.online, w.info.text())
        self.assertIn("ambient", self.bt.reports())
        # Start using the verified connection without blocking on optional
        # controls. Wait for the asynchronous discovery this fixture supports.
        deadline = time.monotonic() + 9
        while w.discovery and time.monotonic() < deadline:
            self.app.processEvents()
            time.sleep(.005)
        self.assertFalse(w.discovery)
        w.refresh(force=True)
        self.assertIn("52%", w.status.text())
        self.assertFalse(w.fields["quick", 1].isEnabled())
        self.assertFalse(w.fields["volume", 0].isEnabled())
        self.assertEqual(writes, [])
        w.actions["amb"].trigger()
        self.wait()
        self.assertTrue(w.focus.isChecked())
        self.assertTrue(w.mode_buttons["amb"].isChecked())
        w.shortcut.emit("nc")
        self.wait()
        self.assertTrue(w.actions["nc"].isChecked())
        self.assertEqual(writes[:2], ["6817010101010c", "6817010100010c"])
        w.bands[0].setValue(3)
        self.assertEqual(w.band_values[0].text(), "+3")
        w.save_eq.click()
        self.wait()
        self.assertEqual(writes[-1], "5800a106080d0a0f0e0c")
        w.choose("touch", 1, 1)
        self.wait()
        self.assertEqual(writes[-1], "d8d10001")
        self.assertEqual(w.fields["touch", 1].currentData(), 1)
        w.choose("conversation", 0, 2)
        self.wait()
        self.assertEqual(writes[-1], "fc0c0201")

        # The backend has an LDAC default even before any codec report.
        # Changing the XM5 quality preference alone cannot activate that label.
        w.nav.button(3).click()
        self.assertEqual(w.codec.text(), "—")
        self.assertNotIn("使用中", w.ldac_details.text())
        w.ldac_details.click()
        self.assertTrue(w.ldac_quality.isVisible())
        w.ldac_quality.click()
        self.wait()
        self.assertEqual(writes[-1], "e80000")
        self.assertFalse(w.ldac_quality.isVisible())
        self.assertEqual(w.codec.text(), "—")

        settings[0x1202] = "02"
        w.ldac_check.click()
        self.wait()
        self.assertEqual(w.codec.text(), "AAC")
        settings[0x1202] = "10"
        w.ldac_check.click()
        self.wait()
        w.ldac_details.click()
        self.assertIn("使用中", w.ldac_details.text())
        w.pc_owner = True
        ok, detail = w.handle_remote(V2Frame(12, 0, bytes.fromhex("6817010101010c")), w.peer.ws)
        self.assertTrue(ok, detail)
        self.assertEqual(w.bt.get_state().ambient_sound_mode.value, "AMBIENT_SOUND")
        self.assertFalse(w.handle_remote(V2Frame(12, 0, bytes.fromhex("240301")), w.peer.ws)[0])
        w.pc_owner = False
        w.link.click()
        self.wait()
        self.assertFalse(w.online)
        self.assertFalse(w.actions["amb"].isEnabled())
        self.assertFalse(w.save_eq.isEnabled())
