import unittest
from unittest.mock import Mock, patch

from xm5_desktop.media_scenes import DesktopControls, due_rules
from xm5_desktop.windows_audio import WindowsAudio


class ControlsTest(unittest.TestCase):
    def test_offline_app_and_clock_only_compete_in_same_tick(self):
        rules = [dict(id="game", priority=2), dict(id="walk", priority=1)]
        triggers = {"game": dict(process="Game.exe"), "walk": dict(time="18:00")}
        self.assertEqual(due_rules(rules, triggers, {"game.exe"}, "18:00")[0], rules[1])
        rules[0]["priority"] = 0
        self.assertEqual(due_rules(rules, triggers, {"game.exe"}, "18:00")[0], rules[0])
        self.assertEqual(due_rules(rules, triggers, set(), "18:00"), [rules[1]])
        self.assertEqual(due_rules(rules, triggers, {"game.exe"}, ""), [rules[0]])

    def test_volume_release_after_source_switch_does_not_write(self):
        view = Mock(dragging="PHONE", target="PC")
        DesktopControls.drag_end(view)
        view.media.assert_not_called()

    def test_repeated_notice_and_offline_replay(self):
        audio = WindowsAudio(Mock())
        audio.allowed = True
        with patch("xm5_desktop.windows_audio.threading.Thread") as thread:
            self.assertTrue(audio.announce("one", "test"))
            audio.speaking = False
            self.assertFalse(audio.announce("one", "test"))
            audio.allowed = False
            self.assertFalse(audio.announce("two", "test"))
            thread.assert_called_once()

    def test_disconnect_cancels_speech_and_drops_late_notice(self):
        view = Mock(bound=True, shared={"active": "PC"}, local={"output": True})
        DesktopControls.network(view, "offline", "")
        view.audio.speech_cancel.set.assert_called_once()
        DesktopControls.network(view, "announce", {"id":"late", "text":"test"})
        view.audio.announce.assert_not_called()
