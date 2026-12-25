"""Comprehensive unittest suite for XM5 Connect Windows Desktop Companion."""

from __future__ import annotations

import base64
import hashlib
import json
import os
import socket
import struct
import sys
import threading
import time
import unittest
import urllib.request
from unittest.mock import Mock

# Ensure desktop root is on sys.path regardless of working directory
DESKTOP_ROOT = os.path.abspath(os.path.join(os.path.dirname(__file__), ".."))
if DESKTOP_ROOT not in sys.path:
    sys.path.insert(0, DESKTOP_ROOT)

from xm5_desktop.bt_client import (
    CompanionController,
    DemoHeadphoneBackend,
    WindowsRfcommBackend,
)
from xm5_desktop.cli import build_parser
from xm5_desktop.hotkeys import (
    GlobalHotkeyManager,
    MOD_ALT,
    MOD_CONTROL,
    MOD_NOREPEAT,
    MOD_SHIFT,
    WM_HOTKEY,
    WM_QUIT,
    parse_hotkey_spec,
)
from xm5_desktop.sync_protocol import (
    CommandPayload,
    ControlHandoffPayload,
    ControlHolder,
    ListeningSessionRecord,
    NotificationPayload,
    SessionSyncPayload,
    StateUpdatePayload,
    SyncMessageType,
    build_command,
    build_control_handoff,
    build_notification,
    build_session_sync,
    build_state_update,
    decode_sync_message,
)
from xm5_desktop.v2_protocol import (
    AmbientSoundEvent,
    AmbientSoundMode,
    AudioCodec,
    AudioCodecEvent,
    BatteryStatusEvent,
    CommandWhitelist,
    ConnectionQualityEvent,
    ConnectionQualityMode,
    DATA_TYPE_ACK,
    DATA_TYPE_MDR_T1,
    DATA_TYPE_MDR_T2,
    DecodeError,
    DecodeSuccess,
    DseeEvent,
    EqPreset,
    EqualizerEvent,
    MultipointDeviceListEvent,
    SpeakToChatConfigEvent,
    SpeakToChatDuration,
    SpeakToChatEnabledEvent,
    SpeakToChatSensitivity,
    V2Frame,
    V2FrameCodec,
    WhitelistAllowed,
    WhitelistBlocked,
    Xm5V2Protocol,
)
from xm5_desktop.voice_notify import VoiceNotifier, VoiceNotifyConfig
from xm5_desktop.web_dashboard import DashboardServer
from xm5_desktop.ws_client import LanSyncClient, WS_GUID, read_server_frame


class TestV2FrameCodec(unittest.TestCase):
    def test_encode_decode_roundtrip_and_escaping(self) -> None:
        # Payload intentionally contains 0x3C, 0x3D, 0x3E to verify XOR 0x10 escaping
        payload = bytes([0x68, 0x17, 0x3C, 0x3D, 0x3E, 0x01, 0x0C])
        frame = V2Frame(data_type=DATA_TYPE_MDR_T1, seq_num=1, payload=payload)
        wire = V2FrameCodec.encode(frame)

        self.assertEqual(wire[0], 0x3E)
        self.assertEqual(wire[-1], 0x3C)
        # Escaped body must never contain raw 0x3C or 0x3E
        inner = wire[1:-1]
        self.assertNotIn(0x3C, inner)
        self.assertNotIn(0x3E, inner)
        # Escaped sequences 3D 2C, 3D 2D, 3D 2E must appear
        self.assertIn(bytes([0x3D, 0x2C]), inner)
        self.assertIn(bytes([0x3D, 0x2D]), inner)
        self.assertIn(bytes([0x3D, 0x2E]), inner)

        decoded = V2FrameCodec.decode_single(wire)
        self.assertIsInstance(decoded, DecodeSuccess)
        assert isinstance(decoded, DecodeSuccess)
        self.assertEqual(decoded.frame, frame)

    def test_checksum_mismatch_rejected(self) -> None:
        frame = V2Frame(DATA_TYPE_MDR_T1, 0, b"\x22\x00")
        wire = bytearray(V2FrameCodec.encode(frame))
        # Flip checksum byte (right before trailing 0x3C)
        wire[-2] ^= 0x01
        res = V2FrameCodec.decode_single(bytes(wire))
        self.assertIsInstance(res, DecodeError)

    def test_ack_and_1bit_seq_toggle(self) -> None:
        self.assertEqual(V2FrameCodec.next_seq(0), 1)
        self.assertEqual(V2FrameCodec.next_seq(1), 0)
        ack = V2FrameCodec.build_ack(0)
        self.assertEqual(ack.data_type, DATA_TYPE_ACK)
        self.assertEqual(ack.seq_num, 1)
        self.assertEqual(ack.payload, b"")
        wire = V2FrameCodec.encode(ack)
        decoded = V2FrameCodec.decode_single(wire)
        self.assertIsInstance(decoded, DecodeSuccess)
        assert isinstance(decoded, DecodeSuccess)
        self.assertEqual(decoded.frame, ack)

    def test_stream_decoder_split_and_coalesced(self) -> None:
        f1 = V2Frame(DATA_TYPE_MDR_T1, 0, b"\x22\x00")
        f2 = V2Frame(DATA_TYPE_MDR_T2, 1, b"\x36\x02")
        combined = b"\x00\xFF" + V2FrameCodec.encode(f1) + V2FrameCodec.encode(f2)

        dec = V2FrameCodec.StreamDecoder()
        results = []
        # Feed 3 bytes at a time
        for i in range(0, len(combined), 3):
            results.extend(dec.feed(combined[i : i + 3]))

        self.assertEqual(len(results), 2)
        self.assertIsInstance(results[0], DecodeSuccess)
        self.assertIsInstance(results[1], DecodeSuccess)
        assert isinstance(results[0], DecodeSuccess) and isinstance(results[1], DecodeSuccess)
        self.assertEqual(results[0].frame, f1)
        self.assertEqual(results[1].frame, f2)


class TestCommandWhitelist(unittest.TestCase):
    def test_blocks_all_dangerous_commands(self) -> None:
        # OTA range 0x30..0x3F
        for opcode in range(0x30, 0x40):
            res = CommandWhitelist.validate_outbound(bytes([opcode, 0x00]), DATA_TYPE_MDR_T1)
            self.assertIsInstance(res, WhitelistBlocked, f"OTA 0x{opcode:02X} must be blocked")

        # Factory reset (0xF8 0x09)
        res = CommandWhitelist.validate_outbound(b"\xF8\x09\x00", DATA_TYPE_MDR_T1)
        self.assertIsInstance(res, WhitelistBlocked)
        assert isinstance(res, WhitelistBlocked)
        self.assertEqual(res.command_name, "FACTORY_RESET_SET")

        # Remote reboot (0x98 0x00 0x16)
        res = CommandWhitelist.validate_outbound(b"\x98\x00\x16\x01", DATA_TYPE_MDR_T1)
        self.assertIsInstance(res, WhitelistBlocked)
        assert isinstance(res, WhitelistBlocked)
        self.assertEqual(res.command_name, "SYSTEM_CONTROL_REBOOT")

        # Legacy V1 NC Optimizer (0x84)
        res = CommandWhitelist.validate_outbound(b"\x84\x00", DATA_TYPE_MDR_T1)
        self.assertIsInstance(res, WhitelistBlocked)

        # Table 2 Unpair (0x3C 0x00 0x02)
        res = CommandWhitelist.validate_outbound(b"\x3C\x00\x02", DATA_TYPE_MDR_T2)
        self.assertIsInstance(res, WhitelistBlocked)
        assert isinstance(res, WhitelistBlocked)
        self.assertEqual(res.command_name, "T2_PERI_UNPAIR")

        # Unknown writes & out-of-range parameters
        self.assertIsInstance(CommandWhitelist.validate_outbound(b"\x77\x01\x02", DATA_TYPE_MDR_T1), WhitelistBlocked)
        self.assertIsInstance(CommandWhitelist.validate_outbound(b"\x68\x17\x01\x01\x01\x00\x00", DATA_TYPE_MDR_T1), WhitelistBlocked)  # level=0 invalid
        self.assertIsInstance(CommandWhitelist.validate_outbound(b"\x68\x17\x01\x01\x01\x00\x15", DATA_TYPE_MDR_T1), WhitelistBlocked)  # level=21 invalid
        self.assertIsInstance(CommandWhitelist.validate_outbound(b"\x58\x00\xA0\x06\x19\x0A\x0A\x0A\x0A\x0A", DATA_TYPE_MDR_T1), WhitelistBlocked)  # band=25 invalid

    def test_allows_all_safe_xm5_v2_builders(self) -> None:
        safe_cmds = [
            Xm5V2Protocol.get_protocol_info(),
            Xm5V2Protocol.get_battery(),
            Xm5V2Protocol.get_audio_codec(),
            Xm5V2Protocol.get_ambient_sound(),
            Xm5V2Protocol.set_ambient_sound(AmbientSoundMode.NOISE_CANCELING, 0, False),  # clamped to 1
            Xm5V2Protocol.set_ambient_sound(AmbientSoundMode.AMBIENT_SOUND, 20, True),
            Xm5V2Protocol.set_ambient_sound(AmbientSoundMode.OFF, 12, False),
            Xm5V2Protocol.set_eq_preset(EqPreset.BASS_BOOST),
            Xm5V2Protocol.set_custom_eq([2, 1, 0, 3, -2], 4),
            Xm5V2Protocol.set_dsee_extreme(True),
            Xm5V2Protocol.set_speak_to_chat_enabled(True),
            Xm5V2Protocol.set_speak_to_chat_config(SpeakToChatSensitivity.HIGH, SpeakToChatDuration.LONG_30S),
            Xm5V2Protocol.set_connection_quality(ConnectionQualityMode.SOUND_QUALITY),
            Xm5V2Protocol.get_multipoint_devices(),
            Xm5V2Protocol.switch_active_audio_device("AA:BB:CC:11:22:33"),
            Xm5V2Protocol.power_off(),
        ]
        for cmd in safe_cmds:
            verdict = CommandWhitelist.validate_outbound(cmd.payload, cmd.data_type)
            self.assertIsInstance(verdict, WhitelistAllowed, f"{cmd.name} should be allowed")


class TestXm5V2ProtocolParsers(unittest.TestCase):
    def test_parse_ambient_eq_dsee_stc_battery_codec_multipoint(self) -> None:
        # NCASM reply
        amb_cmd = Xm5V2Protocol.set_ambient_sound(AmbientSoundMode.AMBIENT_SOUND, 15, True)
        amb_ev = Xm5V2Protocol.parse_inbound(V2Frame(DATA_TYPE_MDR_T1, 0, bytes([0x69]) + amb_cmd.payload[1:]))
        self.assertEqual(amb_ev, AmbientSoundEvent(AmbientSoundMode.AMBIENT_SOUND, 15, True, 0x17))

        # Custom EQ reply
        eq_cmd = Xm5V2Protocol.set_custom_eq([3, -2, 0, 4, 5], -3)
        eq_ev = Xm5V2Protocol.parse_inbound(V2Frame(DATA_TYPE_MDR_T1, 0, bytes([0x59]) + eq_cmd.payload[1:]))
        self.assertEqual(eq_ev, EqualizerEvent(EqPreset.MANUAL, [3, -2, 0, 4, 5], -3))

        # DSEE & Connection quality
        self.assertEqual(Xm5V2Protocol.parse_inbound(V2Frame(DATA_TYPE_MDR_T1, 0, b"\xE7\x01\x01")), DseeEvent(True))
        self.assertEqual(
            Xm5V2Protocol.parse_inbound(V2Frame(DATA_TYPE_MDR_T1, 0, b"\xE7\x00\x01")),
            ConnectionQualityEvent(ConnectionQualityMode.STABLE_CONNECTION),
        )

        # Speak-to-Chat
        self.assertEqual(
            Xm5V2Protocol.parse_inbound(V2Frame(DATA_TYPE_MDR_T1, 0, b"\xF7\x0C\x00\x01")),
            SpeakToChatEnabledEvent(True),
        )
        self.assertEqual(
            Xm5V2Protocol.parse_inbound(V2Frame(DATA_TYPE_MDR_T1, 0, b"\xFB\x0C\x01\x02")),
            SpeakToChatConfigEvent(SpeakToChatSensitivity.HIGH, SpeakToChatDuration.LONG_30S),
        )

        # Battery & Codec
        self.assertEqual(
            Xm5V2Protocol.parse_inbound(V2Frame(DATA_TYPE_MDR_T1, 0, b"\x23\x00\x58\x01")),
            BatteryStatusEvent(88, True),
        )
        self.assertEqual(
            Xm5V2Protocol.parse_inbound(V2Frame(DATA_TYPE_MDR_T1, 0, b"\x13\x02\x10")),
            AudioCodecEvent(AudioCodec.LDAC),
        )

        # Multipoint list (Table 2, with COD)
        mac = b"AA:BB:CC:11:22:01"
        name = b"Windows PC"
        mp_payload = bytes([0x37, 0x02, 0x01]) + mac + bytes([0x01, 0x00, 0x00, 0x00, len(name)]) + name + bytes([0x01])
        mp_ev = Xm5V2Protocol.parse_inbound(V2Frame(DATA_TYPE_MDR_T2, 0, mp_payload))
        self.assertIsInstance(mp_ev, MultipointDeviceListEvent)
        assert isinstance(mp_ev, MultipointDeviceListEvent)
        self.assertEqual(mp_ev.active_mac, "AA:BB:CC:11:22:01")
        self.assertTrue(mp_ev.devices[0].is_playing_audio)


class TestSyncProtocolFiveTypes(unittest.TestCase):
    def test_all_five_message_types_roundtrip(self) -> None:
        # 1. state_update
        su = StateUpdatePayload(
            battery_level=91,
            codec="LDAC",
            ambient_sound_mode="AMBIENT_SOUND",
            ambient_sound_level=14,
            focus_on_voice=True,
            eq_preset="VOCAL",
            eq_bands=[-2, 1, 4, 2, -1],
            clear_bass=1,
            control_holder=ControlHolder.PC,
            connected_devices=[
                {"macAddress": "AA:BB:CC:11:22:01", "name": "PC", "isConnected": True, "isPlayingAudio": True, "isLocked": False}
            ],
        )
        raw = build_state_update(su, timestamp_ms=1730000000001)
        env, parsed = decode_sync_message(raw)
        self.assertEqual(env.msg_type, SyncMessageType.STATE_UPDATE)
        self.assertEqual(env.timestamp_ms, 1730000000001)
        self.assertIsInstance(parsed, StateUpdatePayload)
        self.assertEqual(parsed.battery_level, 91)
        self.assertEqual(parsed.control_holder, ControlHolder.PC)
        self.assertEqual(len(parsed.connected_devices), 1)

        # 2. command
        raw = build_command("set_ambient_sound", {"mode": "AMBIENT_SOUND", "level": 12, "focusOnVoice": True})
        env, parsed = decode_sync_message(raw)
        self.assertEqual(env.msg_type, SyncMessageType.COMMAND)
        self.assertIsInstance(parsed, CommandPayload)
        self.assertEqual(parsed.action, "set_ambient_sound")
        self.assertEqual(parsed.params["level"], 12)

        # 3. notification
        raw = build_notification("WeChat", "Alice", "Meet at 5pm?", speak=True)
        env, parsed = decode_sync_message(raw)
        self.assertEqual(env.msg_type, SyncMessageType.NOTIFICATION)
        self.assertIsInstance(parsed, NotificationPayload)
        self.assertEqual(parsed.app, "WeChat")
        self.assertEqual(parsed.sender, "Alice")
        self.assertTrue(parsed.speak)

        # 4. control_handoff
        raw = build_control_handoff(ControlHolder.PC, action="request", reason="user_click")
        env, parsed = decode_sync_message(raw)
        self.assertEqual(env.msg_type, SyncMessageType.CONTROL_HANDOFF)
        self.assertIsInstance(parsed, ControlHandoffPayload)
        self.assertEqual(parsed.target, ControlHolder.PC)
        self.assertEqual(parsed.action, "request")

        # 5. session_sync
        rec = ListeningSessionRecord(
            start_time_ms=1000,
            end_time_ms=2000,
            duration_minutes=25,
            ambient_mode="NOISE_CANCELING",
            codec="LDAC",
            eq_preset="MANUAL",
            avg_volume_percent=58,
        )
        raw = build_session_sync([rec], device="PHONE")
        env, parsed = decode_sync_message(raw)
        self.assertEqual(env.msg_type, SyncMessageType.SESSION_SYNC)
        self.assertIsInstance(parsed, SessionSyncPayload)
        self.assertEqual(parsed.device, "PHONE")
        self.assertEqual(len(parsed.sessions), 1)
        self.assertEqual(parsed.sessions[0].duration_minutes, 25)


class TestDemoBackendHandoffAndDashboard(unittest.TestCase):
    def test_demo_backend_and_whitelist_enforcement(self) -> None:
        backend = DemoHeadphoneBackend(auto_connect=True)
        self.assertEqual(backend.get_state().connection_state, "CONNECTED")

        ok, _ = backend.set_ambient_sound(AmbientSoundMode.AMBIENT_SOUND, 16, True)
        self.assertTrue(ok)
        st = backend.get_state()
        self.assertEqual(st.ambient_sound_mode, AmbientSoundMode.AMBIENT_SOUND)
        self.assertEqual(st.ambient_sound_level, 16)
        self.assertTrue(st.focus_on_voice)

        ok, _ = backend.set_custom_eq([4, 2, 0, -1, 3], 5)
        self.assertTrue(ok)
        st = backend.get_state()
        self.assertEqual(st.eq_bands, [4, 2, 0, -1, 3])
        self.assertEqual(st.clear_bass, 5)

        # Dangerous OTA payload must be blocked and logged
        ok, reason = backend.send_raw_checked(DATA_TYPE_MDR_T1, b"\x33\x01\x02", name="OTA_ATTACK")
        self.assertFalse(ok)
        self.assertIn("prohibited", reason.lower())
        self.assertTrue(any(entry.blocked_by_whitelist for entry in backend.get_logs()))

    def test_control_handoff_state_machine_and_voice_notifier(self) -> None:
        spoken_log = []
        notifier = VoiceNotifier(
            config=VoiceNotifyConfig(enabled=True, only_when_pc_active=True),
            speaker=lambda text, rate, vol: spoken_log.append((text, rate, vol)) or True,
            start_worker=False,
        )
        ctrl = CompanionController(demo_mode=True, voice_notifier=notifier)
        try:
            self.assertEqual(ctrl.control_holder, ControlHolder.PC)
            self.assertEqual(ctrl.backend.get_state().connection_state, "CONNECTED")

            # Hand control to PHONE -> local RFCOMM disconnects
            ok, _ = ctrl.request_control_handoff(ControlHolder.PHONE, reason="test")
            self.assertTrue(ok)
            self.assertEqual(ctrl.control_holder, ControlHolder.PHONE)
            self.assertEqual(ctrl.backend.get_state().connection_state, "DISCONNECTED")

            # Reclaim control on PC -> local backend reconnects
            ok, _ = ctrl.request_control_handoff(ControlHolder.PC, reason="test")
            self.assertTrue(ok)
            self.assertEqual(ctrl.control_holder, ControlHolder.PC)
            self.assertEqual(ctrl.backend.get_state().connection_state, "CONNECTED")

            # Voice notification spoken when PC is active
            item = ctrl.handle_notification("微信", "张三", "晚上一起吃饭吗？")
            self.assertTrue(item.spoken)
            self.assertEqual(len(spoken_log), 1)
            self.assertIn("张三", spoken_log[0][0])

            # Disable TTS -> notification logged but not spoken
            notifier.update_config(enabled=False)
            item2 = ctrl.handle_notification("微信", "李四", "静音测试")
            self.assertFalse(item2.spoken)
            self.assertEqual(len(spoken_log), 1)
        finally:
            ctrl.shutdown()

    def test_failed_direct_connection_does_not_claim_pc(self) -> None:
        ctrl = CompanionController(demo_mode=False)
        try:
            ok, _ = ctrl.request_control_handoff(ControlHolder.PC)
            self.assertFalse(ok)
            self.assertEqual(ctrl.control_holder, ControlHolder.PHONE)
            ctrl.ws_client.send_control_handoff = Mock()
            ctrl._on_ws_control_handoff(ControlHandoffPayload(target=ControlHolder.PC), None)
            ctrl.ws_client.send_control_handoff.assert_not_called()
            self.assertEqual(ctrl.control_holder, ControlHolder.PHONE)
        finally:
            ctrl.shutdown()

    def test_rfcomm_requires_ack_and_fresh_readback(self) -> None:
        for ack, expected in [(False, "ACK timeout"), (True, "readback timeout")]:
            with self.subTest(ack=ack):
                bt = WindowsRfcommBackend()
                bt._sock = Mock()
                bt._state.connection_state = "CONNECTED"
                bt._ack_event.wait = Mock(return_value=ack)
                bt._ambient_reply.wait = Mock(return_value=False)
                ok, message = bt.set_ambient_sound(AmbientSoundMode.NOISE_CANCELING)
                self.assertFalse(ok)
                self.assertIn(expected, message)
                self.assertEqual(bt.get_state().connection_state, "DISCONNECTED")

    def test_rfcomm_rejects_conflicting_readback(self) -> None:
        bt = WindowsRfcommBackend()
        bt._sock = Mock()
        bt._state.connection_state = "CONNECTED"
        bt._ack_event.wait = Mock(return_value=True)
        bt._ambient_reply.wait = Mock(return_value=True)
        ok, message = bt.set_ambient_sound(AmbientSoundMode.AMBIENT_SOUND)
        self.assertFalse(ok)
        self.assertIn("different", message)
        self.assertEqual(bt._sock.sendall.call_count, 2)
        bt.disconnect()

    def test_rfcomm_backend_graceful_error_without_mac(self) -> None:
        bt = WindowsRfcommBackend()
        ok, msg = bt.connect(address=None)
        self.assertFalse(ok)
        self.assertIn("MAC", msg)
        self.assertEqual(bt.get_state().connection_state, "ERROR")

    def test_dashboard_http_server_html_and_api(self) -> None:
        notifier = VoiceNotifier(speaker=lambda *_: True, start_worker=False)
        ctrl = CompanionController(demo_mode=True, voice_notifier=notifier)
        server = DashboardServer(ctrl, host="127.0.0.1", port=0)
        server.start()
        try:
            # 1. Verify HTML & Sound Connect dark palette
            with urllib.request.urlopen(server.url + "/", timeout=3.0) as resp:
                self.assertEqual(resp.status, 200)
                html = resp.read().decode("utf-8")
                self.assertIn("#121212", html)
                self.assertIn("#232325", html)
                self.assertIn("#4C8DF6", html)
                self.assertIn("接管耳机控制权", html)

            # 2. Verify GET /api/state
            with urllib.request.urlopen(server.url + "/api/state", timeout=3.0) as resp:
                state = json.loads(resp.read().decode("utf-8"))
                self.assertEqual(state["headphone"]["deviceName"], "WH-1000XM5")
                self.assertEqual(state["controlHolder"], "PC")

            # 3. Verify POST /api/ambient
            req = urllib.request.Request(
                server.url + "/api/ambient",
                data=json.dumps({"mode": "AMBIENT_SOUND", "level": 18, "focusOnVoice": True}).encode("utf-8"),
                headers={"Content-Type": "application/json"},
                method="POST",
            )
            with urllib.request.urlopen(req, timeout=3.0) as resp:
                res = json.loads(resp.read().decode("utf-8"))
                self.assertTrue(res["ok"])

            # 4. Verify POST /api/whitelist/test blocks all 3 dangerous probes
            req = urllib.request.Request(
                server.url + "/api/whitelist/test",
                data=b"{}",
                headers={"Content-Type": "application/json"},
                method="POST",
            )
            with urllib.request.urlopen(req, timeout=3.0) as resp:
                res = json.loads(resp.read().decode("utf-8"))
                self.assertTrue(res["ok"])
                self.assertEqual(res["blockedCount"], 3)
        finally:
            server.stop()
            ctrl.shutdown()

    def test_stdlib_ws_client_loopback_handshake_and_sync(self) -> None:
        """Spin up a minimal RFC 6455 loopback server and verify LanSyncClient end-to-end."""
        received_from_client = []
        client_got_state = threading.Event()
        client_got_notif = threading.Event()
        server_sock = socket.socket(socket.AF_INET, socket.SOCK_STREAM)
        server_sock.bind(("127.0.0.1", 0))
        server_sock.listen(1)
        port = server_sock.getsockname()[1]

        def send_unmasked_text(conn: socket.socket, text: str) -> None:
            data = text.encode("utf-8")
            hdr = bytearray([0x81])
            if len(data) < 126:
                hdr.append(len(data))
            else:
                hdr.append(126)
                hdr.extend(struct.pack("!H", len(data)))
            conn.sendall(bytes(hdr) + data)

        def server_worker() -> None:
            conn, _ = server_sock.accept()
            try:
                req = conn.recv(4096).decode("latin-1")
                ws_key = ""
                for line in req.split("\r\n"):
                    if line.lower().startswith("sec-websocket-key:"):
                        ws_key = line.split(":", 1)[1].strip()
                accept = base64.b64encode(hashlib.sha1((ws_key + WS_GUID).encode("ascii")).digest()).decode("ascii")
                conn.sendall(
                    (
                        "HTTP/1.1 101 Switching Protocols\r\n"
                        "Upgrade: websocket\r\n"
                        "Connection: Upgrade\r\n"
                        f"Sec-WebSocket-Accept: {accept}\r\n\r\n"
                    ).encode("ascii")
                )
                # Read initial request_state command from client
                opcode, payload = read_server_frame(conn)
                if opcode == 0x01:
                    received_from_client.append(payload.decode("utf-8"))

                # Push state_update & notification to desktop client
                send_unmasked_text(conn, build_state_update(StateUpdatePayload(battery_level=77, codec="LDAC")))
                send_unmasked_text(conn, build_notification("Telegram", "Bob", "Loopback ping"))

                # Wait briefly for client command
                conn.settimeout(2.0)
                try:
                    op2, p2 = read_server_frame(conn)
                    if op2 == 0x01:
                        received_from_client.append(p2.decode("utf-8"))
                except Exception:
                    pass
            finally:
                conn.close()
                server_sock.close()

        t = threading.Thread(target=server_worker, daemon=True)
        t.start()

        got_states = []
        got_notifs = []
        client = LanSyncClient(
            on_state_update=lambda p, _e: (got_states.append(p), client_got_state.set()),
            on_notification=lambda p, _e: (got_notifs.append(p), client_got_notif.set()),
            auto_reconnect=False,
        )
        try:
            client.connect(f"ws://127.0.0.1:{port}")
            self.assertTrue(client_got_state.wait(timeout=3.0))
            self.assertTrue(client_got_notif.wait(timeout=3.0))
            self.assertEqual(got_states[0].battery_level, 77)
            self.assertEqual(got_notifs[0].sender, "Bob")

            self.assertTrue(client.send_command("set_dsee", {"enabled": True}))
            t.join(timeout=3.0)
            self.assertGreaterEqual(len(received_from_client), 2)
            _, cmd0 = decode_sync_message(received_from_client[0])
            self.assertEqual(cmd0.action, "request_state")
            _, cmd1 = decode_sync_message(received_from_client[1])
            self.assertEqual(cmd1.action, "set_dsee")
        finally:
            client.disconnect()


class _FakeWin32HotkeyApi:
    """In-memory mock of Win32 RegisterHotKey / GetMessageW for deterministic testing."""

    def __init__(self, fail_vk: int = -1) -> None:
        self.fail_vk = fail_vk
        self.registered: dict[int, tuple[int, int]] = {}
        self.unregistered: list[int] = []
        self._queue: list[tuple[int, int, int]] = []
        self._cond = threading.Condition()

    def register_hotkey(self, hotkey_id: int, modifiers: int, vk: int) -> bool:
        if vk == self.fail_vk:
            return False
        self.registered[hotkey_id] = (modifiers, vk)
        return True

    def unregister_hotkey(self, hotkey_id: int) -> bool:
        self.unregistered.append(hotkey_id)
        self.registered.pop(hotkey_id, None)
        return True

    def get_current_thread_id(self) -> int:
        return 4242

    def push_hotkey(self, hotkey_id: int) -> None:
        with self._cond:
            self._queue.append((1, WM_HOTKEY, hotkey_id))
            self._cond.notify()

    def get_message(self) -> tuple[int, int, int]:
        with self._cond:
            while not self._queue:
                self._cond.wait(timeout=2.0)
            return self._queue.pop(0)

    def post_quit(self, thread_id: int) -> bool:
        with self._cond:
            self._queue.append((0, WM_QUIT, 0))
            self._cond.notify()
        return True


class TestGlobalHotkeys(unittest.TestCase):
    def test_parse_hotkey_spec_valid_and_invalid(self) -> None:
        mods, vk = parse_hotkey_spec("Ctrl+Alt+N")
        self.assertEqual(mods, MOD_CONTROL | MOD_ALT | MOD_NOREPEAT)
        self.assertEqual(vk, ord("N"))

        mods2, vk2 = parse_hotkey_spec("Shift+Ctrl+F5", norepeat=False)
        self.assertEqual(mods2, MOD_SHIFT | MOD_CONTROL)
        self.assertEqual(vk2, 0x74)

        with self.assertRaises(ValueError):
            parse_hotkey_spec("N")
        with self.assertRaises(ValueError):
            parse_hotkey_spec("Ctrl+Alt+INVALIDKEY")
        with self.assertRaises(ValueError):
            parse_hotkey_spec("")

    def test_hotkey_registration_dispatch_and_dashboard_status(self) -> None:
        fake_api = _FakeWin32HotkeyApi()
        triggered = []
        done_event = threading.Event()

        def on_trigger(binding, msg):
            triggered.append((binding.action_id, msg))
            if len(triggered) >= 4:
                done_event.set()

        notifier = VoiceNotifier(speaker=lambda *_: True, start_worker=False)
        ctrl = CompanionController(demo_mode=True, voice_notifier=notifier)
        mgr = GlobalHotkeyManager(ctrl, api=fake_api, on_trigger=on_trigger)
        ctrl.attach_hotkey_manager(mgr)
        try:
            self.assertTrue(mgr.start())
            self.assertTrue(mgr.is_active)
            self.assertEqual(len(fake_api.registered), 4)

            # Check /api/state snapshot reflects active hotkeys
            snap = ctrl.get_dashboard_snapshot()
            self.assertTrue(snap["hotkeys"]["active"])
            self.assertEqual(snap["hotkeys"]["registeredCount"], 4)

            # Simulate WM_HOTKEY presses: AMB (2), OFF (3), NC (1), HANDOFF (4)
            fake_api.push_hotkey(2)
            fake_api.push_hotkey(3)
            fake_api.push_hotkey(1)
            fake_api.push_hotkey(4)
            self.assertTrue(done_event.wait(timeout=3.0))

            self.assertEqual([t[0] for t in triggered], ["amb", "off", "nc", "handoff"])
            self.assertEqual(ctrl.control_holder, ControlHolder.PHONE)
            self.assertEqual(mgr.status_dict()["triggerCount"], 4)

            mgr.stop()
            self.assertFalse(mgr.is_active)
            self.assertEqual(sorted(fake_api.unregistered), [1, 2, 3, 4])
        finally:
            ctrl.shutdown()

    def test_cli_accepts_hotkeys_flag_and_launcher_exists(self) -> None:
        parser = build_parser()
        args = parser.parse_args(["serve", "--demo", "--hotkeys", "--no-browser"])
        self.assertTrue(args.demo)
        self.assertTrue(args.hotkeys)
        self.assertTrue(args.no_browser)

        bat_path = os.path.join(DESKTOP_ROOT, "start_xm5_desktop.bat")
        self.assertTrue(os.path.isfile(bat_path))
        with open(bat_path, "r", encoding="utf-8") as fh:
            bat_content = fh.read()
        self.assertIn("run_desktop.py", bat_content)
        self.assertIn("--demo", bat_content)
        self.assertIn("--hotkeys", bat_content)


if __name__ == "__main__":
    unittest.main()
