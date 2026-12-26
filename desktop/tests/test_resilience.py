"""Transport stress tests with no writes to physical headphones or user credentials."""
from concurrent.futures import ThreadPoolExecutor
import base64
from pathlib import Path
import tempfile
import threading
import unittest
from unittest.mock import Mock, patch

from PySide6.QtCore import QBuffer, QIODevice
from PySide6.QtGui import QImage
from xm5_desktop.bt_client import WindowsRfcommBackend
from xm5_desktop.artwork import Covers, QQIndex, cover_key, thumbnail
from xm5_desktop.companion import Companion, PhoneHeadset, state_signature
from xm5_desktop.v2_protocol import AmbientSoundMode, V2Frame


REPORT = V2Frame(12, 0, bytes.fromhex("6717010100010c"))
NOTIFY = V2Frame(12, 0, bytes.fromhex("6917010100010c"))


class ResilienceTests(unittest.TestCase):
    def test_reconciliation_is_not_a_live_read_and_matches_android(self):
        peer = PhoneHeadset(Mock())
        peer.receive(REPORT)
        peer._waiting_for = "ambient"
        peer.receive(REPORT, snapshot=True)
        self.assertEqual(peer._waiting_for, "ambient")
        peer.receive(REPORT)
        self.assertIsNone(peer._waiting_for)
        reports = dict(peer.reports(), battery=bytes.fromhex("3400"))
        self.assertEqual(state_signature(reports), 530794745)
        self.assertNotEqual(state_signature(peer.reports()), state_signature(reports))

    def test_concurrent_reads_with_loss_late_data_and_stale_ids(self):
        commands = []
        delayed = []
        lost = 0

        def send(op, **fields):
            nonlocal lost
            request = fields["id"]
            commands.append(request)
            # A previous command cannot satisfy the current waiter.
            peer.finished({"id": request - 1, "ok": True})
            if request % 61 == 0:
                lost += 1
                peer.finished({"id": request, "ok": False})
            elif request % 31 == 0:
                peer.finished({"id": request, "ok": True})
                timer = threading.Timer(.015, peer.receive, args=(REPORT,))
                delayed.append(timer)
                timer.start()
            else:
                peer.receive(REPORT)
                peer.finished({"id": request, "ok": True})
            return True

        peer = PhoneHeadset(send)
        peer.receive(REPORT)
        with ThreadPoolExecutor(max_workers=8) as pool:
            results = list(pool.map(peer.read_setting, ["ambient"] * 1024))
        for timer in delayed:
            timer.join()
        self.assertTrue(all(ok for ok, _ in results))
        self.assertEqual(len(commands), 1024 + lost)
        self.assertEqual(commands, list(range(1, len(commands) + 1)))
        self.assertGreater(len(delayed), 30)
        self.assertGreater(lost, 15)

    def test_unsolicited_notification_does_not_replace_dropped_get(self):
        calls = []

        def send(op, **fields):
            calls.append(fields["data"])
            peer.receive(NOTIFY if len(calls) == 1 else REPORT)
            peer.finished({"id": fields["id"], "ok": True})
            return True

        peer = PhoneHeadset(send)
        peer.receive(REPORT)
        self.assertTrue(peer.read_setting("ambient")[0])
        self.assertEqual(calls, ["6617", "6617"])

    def test_disconnect_during_write_never_replays_after_reconnect(self):
        calls = []

        def send(op, **fields):
            calls.append(fields["data"])
            peer.disconnect()
            peer.receive(REPORT)
            peer.finished({"id": fields["id"], "ok": True})
            return True

        peer = PhoneHeadset(send)
        peer.receive(REPORT)
        for _ in range(100):
            ok, _ = peer.set_ambient_sound(AmbientSoundMode.OFF)
            self.assertFalse(ok)
        self.assertEqual(len(calls), 100)

    def test_missed_readback_on_live_socket_marks_state_stale_without_replaying(self):
        backend = WindowsRfcommBackend()
        backend._sock = Mock()
        backend._state.connection_state = "CONNECTED"
        backend._reports["ambient"] = REPORT.payload[2:]
        backend.received["ambient"] = 1
        backend._ack_event.wait = Mock(return_value=True)
        backend._ambient_reply.wait = Mock(return_value=False)
        self.assertFalse(backend.set_ambient_sound(AmbientSoundMode.OFF)[0])
        self.assertEqual(backend._sock.sendall.call_count, 3)
        self.assertEqual(backend.get_state().connection_state, "CONNECTED")
        self.assertNotIn("ambient", backend.received)
        backend.disconnect()

    def test_saved_host_works_when_discovery_cannot_start(self):
        prefs = Mock()
        prefs.contains.return_value = False
        prefs.value.side_effect = {"phonePin": "1" * 64, "phoneHost": "192.168.0.3"}.get
        peer = Companion(prefs, Mock())
        peer.connection_log = Mock()
        peer.session = Mock(side_effect=lambda host: peer.stop.set())
        with patch("xm5_desktop.companion.Zeroconf", side_effect=RuntimeError("no discovery")):
            peer.run()
        peer.session.assert_called_once_with("192.168.0.3")
        self.assertFalse(peer.authorization_lost)

    def test_unavailable_vault_cannot_break_an_accepted_session(self):
        prefs = Mock()
        prefs.contains.return_value = False
        prefs.value.side_effect = {"phonePin": "a" * 64, "phoneHost": "192.168.0.3"}.get
        peer = Companion(prefs, Mock())
        peer.connection_log = Mock()
        with patch("xm5_desktop.companion.win32cred.CredRead", side_effect=ModuleNotFoundError("win32timezone")), \
                patch("xm5_desktop.companion.win32cred.CredWrite", side_effect=ImportError()), \
                patch.object(peer, "save_token") as save:
            peer.remember("b" * 64, peer.pin, peer.host)
        save.assert_called_once()
        prefs.sync.assert_called_once()
        self.assertFalse(peer.authorization_lost)
        peer.connection_log.assert_called_once()

    def test_different_phone_never_receives_credential(self):
        prefs = Mock()
        prefs.contains.return_value = False
        prefs.value.return_value = "0" * 64
        peer = Companion(prefs, Mock())
        with patch("xm5_desktop.companion.connect") as connect:
            ws = connect.return_value.__enter__.return_value
            ws.socket.getpeercert.return_value = b"other phone"
            with self.assertRaises(ValueError):
                peer.session("192.168.0.3")
            ws.send.assert_not_called()


class CoverTests(unittest.TestCase):
    def setUp(self):
        temp = tempfile.TemporaryDirectory()
        self.addCleanup(temp.cleanup)
        self.root = Path(temp.name)
        self.track = dict(title=" A ", artist="歌手", album="专辑", player="QQ 音乐", id="one")

    def test_same_identity_as_android_and_disambiguate_by_length(self):
        self.assertEqual(cover_key(self.track), "4cf21e211e5da1e03eb6fbbdf431f8aea9f6db0e6c221c4f14f1a574c5b4942b")
        pics = self.root / "QQMusicPicture"
        lyrics = self.root / "QQMusicLyricNew"
        pics.mkdir()
        lyrics.mkdir()
        art = pics / "歌手_专辑_300.jpg"
        art.touch()
        (lyrics / "歌手 - Ａ - 123 - 专辑_qm.qrc").touch()
        (lyrics / "歌手 - A - 150 - 现场_qm.qrc").touch()
        index = QQIndex([self.root])
        self.assertEqual(index.find(self.track), art)
        self.track["album"] = ""
        self.assertIsNone(index.find(self.track))
        self.track["durationSec"] = 124
        self.assertEqual(index.find(self.track), art)
        self.assertIsNone(index.find(dict(self.track, artist="另一位")))

    def test_only_linked_offered_art_is_accepted_and_cache_is_bounded(self):
        cache = Covers(self.root)
        cache.index = QQIndex([])
        cache.link("test")
        key = cover_key(self.track)
        buffer = QBuffer()
        buffer.open(QIODevice.WriteOnly)
        image = QImage(512, 512, QImage.Format_RGB32)
        image.fill(0x33aa55)
        self.assertTrue(image.save(buffer, "PNG"))
        art = thumbnail(bytes(buffer.data()))
        self.assertLessEqual(len(art), 9000)
        self.assertEqual(QImage.fromData(art).width(), 200)
        self.assertIsNone(thumbnail(b"invalid"))
        msg = dict(op="coverData", key=key, address="test", data=base64.b64encode(art).decode())
        send = Mock(return_value=True)
        self.assertFalse(cache.receive(msg, send))
        cache.enqueue([self.track])
        cache.tick(send)
        self.assertFalse(cache.receive(dict(msg, address="different"), send))
        self.assertFalse(cache.receive(dict(msg, data="x" * 12001), send))
        self.assertTrue(cache.receive(msg, send))
        self.assertTrue(cache.lookup(self.track).is_file())
        self.assertFalse(cache.receive(msg, send))

    def test_grey_note_in_old_cache_is_replaced_and_never_offered_as_cover(self):
        def jpeg(image):
            buffer = QBuffer()
            buffer.open(QIODevice.WriteOnly)
            self.assertTrue(image.save(buffer, "JPEG"))
            return bytes(buffer.data())

        image = QImage(200, 200, QImage.Format_RGB32)
        image.fill(0x333333)
        for y in range(60, 146):
            for x in range(54, 146):
                if 80 < x < 120 and (y < 85 or y > 110):
                    continue
                image.setPixel(x, y, 0x5b5b5b)
        note = jpeg(image)
        self.assertIsNone(thumbnail(note))
        cache = Covers(self.root)
        cache.index = QQIndex([self.root])
        path = self.root / (cover_key(self.track) + ".jpg")
        path.write_bytes(note)
        cache.link("test")
        cache.enqueue([self.track])
        send = Mock(return_value=True)
        cache.tick(send)
        self.assertFalse(send.call_args.kwargs["has"])
        image.fill(0x555555)  # A real greyscale image is still valid.
        art = jpeg(image)
        self.assertTrue(cache.save(cover_key(self.track), art))
        self.assertEqual(path, cache.lookup(self.track))
        self.assertFalse(cache.save(cover_key(self.track), note))
