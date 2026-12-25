"""Regression tests for third-stage collaboration."""
import unittest
from unittest.mock import Mock
from xm5_desktop.companion import PhoneHeadset, local_ip, query_for
from xm5_desktop.v2_protocol import V2Frame, AmbientSoundMode, Xm5V2Protocol as Sony


class CollaborationTests(unittest.TestCase):
    def test_supported_headers_only(self):
        self.assertIsNone(query_for(V2Frame(12, 0, bytes.fromhex("240301"))))
        self.assertEqual(query_for(V2Frame(12, 0, bytes.fromhex("6617"))), "ambient")
        self.assertTrue(local_ip("192.168.10.5"))
        self.assertFalse(local_ip("127.0.0.1"))
        self.assertFalse(local_ip("8.8.8.8"))

    def test_offline_does_not_replay(self):
        send = Mock(return_value=True)
        peer = PhoneHeadset(send)
        peer.receive(V2Frame(12, 0, bytes.fromhex("6717010100010c")))
        self.assertEqual(peer.get_state().connection_state, "CONNECTED")
        peer.disconnect()
        ok, _ = peer.set_ambient_sound(AmbientSoundMode.OFF)
        self.assertFalse(ok)
        send.assert_not_called()
        self.assertEqual(peer.reports(), {})

    def test_fresh_confirmed_report_required(self):
        commands = []
        def send(op, **fields):
            commands.append(fields["data"])
            if fields["data"] == "6617":
                peer.receive(V2Frame(12, 0, bytes.fromhex("6717010101010c")))
            peer.finished({"id": fields["id"] - 1, "ok": False})
            peer.finished({"id": fields["id"], "ok": True})
            return True

        peer = PhoneHeadset(send)
        peer.receive(V2Frame(12, 0, bytes.fromhex("6717010100010c")))
        ok, msg = peer.set_ambient_sound(AmbientSoundMode.AMBIENT_SOUND, 12, True)
        self.assertTrue(ok, msg)
        self.assertEqual(commands, ["6817010101010c", "6617"])
        self.assertEqual(peer.get_state().ambient_sound_mode, AmbientSoundMode.AMBIENT_SOUND)

    def test_ack_without_fresh_reply_does_not_verify(self):
        def send(op, **fields):
            peer.finished({"id": fields["id"], "ok":True})
            return True
        peer = PhoneHeadset(send)
        peer.receive(V2Frame(12, 0, bytes.fromhex("6717010100010c")))
        ok, _ = peer.set_ambient_sound(AmbientSoundMode.NOISE_CANCELING, 12, True)
        self.assertFalse(ok)
