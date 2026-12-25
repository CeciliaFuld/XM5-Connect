"""Regressions from XM5 multipoint switching and fast EQ edits; no radio or LAN."""
import json
import tempfile
import threading
import unittest
from pathlib import Path
from unittest.mock import Mock

from PySide6.QtCore import QSettings
from xm5_desktop.companion import PhoneHeadset
from xm5_desktop.eq_library import EqLibrary
from xm5_desktop.v2_protocol import AudioCodec, V2Frame, Xm5V2Protocol as Sony


class LinkTests(unittest.TestCase):
    def test_preset_merge_and_deletion_survive_reconnect(self):
        with tempfile.TemporaryDirectory() as folder:
            path = str(Path(folder) / "test.ini")
            prefs = QSettings(path, QSettings.IniFormat)
            key = "1" * 32
            curve = [-4, 1, 3, 2, 3, 0]
            prefs.setValue("eq/library", json.dumps({
                "local": {key: {"name": "original", "values": curve}}, "active": key,
                "aliases": {"161": "studio"}, "hidden": [17],
            }))
            send = Mock()
            library = EqLibrary(prefs, send)
            self.assertEqual(library.active, key)
            self.assertEqual(library.aliases["161"], "studio")
            self.assertIn(17, library.hidden)
            library.network("ready", {})
            send.assert_called_once_with("eqOpen")
            library.network("eqReady", {})
            old = library.records[key]
            edited = dict(old, name="phone", rev="0000000000002-" + "a" * 32)
            self.assertTrue(library.network("eqEntry", {"item": edited}))
            self.assertFalse(library.network("eqEntry", {"item": old}))
            library.put(key, "desktop", [0, 0, 0, 0, 0, 1])
            self.assertEqual(send.call_args.kwargs["item"]["curve"][-1], 1)
            library.remove(key)
            library = EqLibrary(prefs, send)
            self.assertFalse(library.network("eqEntry", {"item": edited}))
            self.assertNotIn(key, library.local)
            self.assertIsNone(library.active)
            self.assertFalse(library.network("eqEntry", {"item": dict(edited, id="2" * 32, curve=[True] * 6)}))
            self.assertFalse(library.network("eqEntry", {"item": dict(edited, id="2" * 32, deleted="false")}))

    def test_multipoint_invalidates_old_codec_before_next_response(self):
        backend = PhoneHeadset(Mock())
        def select(slot):
            packet = bytearray.fromhex("370202")
            for i, title in enumerate((b"phone", b"desktop"), 1):
                packet.extend(f"12:34:56:78:90:0{i}".encode("ascii"))
                packet.extend([i, 0, 0, 0, len(title)])
                packet.extend(title)
            packet.append(slot)
            backend.receive(V2Frame(14, 0, bytes(packet)))
        select(1)
        backend.receive(V2Frame(12, 0, bytes.fromhex("130210")))
        select(1)
        self.assertEqual(backend.get_state().codec, AudioCodec.LDAC)
        select(2)
        self.assertNotIn("codec", backend.reports())
        self.assertEqual(backend.get_state().codec, AudioCodec.UNKNOWN)
        backend.receive(V2Frame(12, 0, bytes.fromhex("130202")))
        self.assertEqual(backend.get_state().codec, AudioCodec.AAC)

    def test_late_reply_and_read_retry_do_not_duplicate_write(self):
        commands = []
        def send(op, **msg):
            commands.append(msg["data"])
            # The first GET fails. The next completion races ahead of its data.
            backend.finished({"id": msg["id"], "ok": len(commands) != 2})
            if len(commands) == 3:
                threading.Timer(.03, backend.receive, [V2Frame(12, 0, bytes.fromhex(
                    "5700a0060a060b0d0c0d"))]).start()
            return True
        backend = PhoneHeadset(send)
        backend.receive(V2Frame(12, 0, bytes.fromhex("67170101000101")))
        command = Sony.set_custom_eq([-4, 1, 3, 2, 3], 0)
        ok, message = backend.write_setting("eq", command)
        self.assertTrue(ok, message)
        self.assertEqual(commands, ["5800a0060a060b0d0c0d", "5600", "5600"])

    def test_handoff_cancels_old_request_and_drops_reports(self):
        sent = []
        def send(op, **msg):
            sent.append(msg["id"])
            backend.disconnect()
            backend.finished({"id": msg["id"], "ok": True})
            return True
        backend = PhoneHeadset(send)
        backend.receive(V2Frame(12, 0, bytes.fromhex("67170101000101")))
        self.assertFalse(backend.read_setting("eq")[0])
        self.assertEqual(len(sent), 1)
        self.assertEqual(backend.reports(), {})
