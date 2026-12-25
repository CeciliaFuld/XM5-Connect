import sqlite3
import threading
import unittest
from unittest.mock import Mock, patch

from xm5_desktop.music import MusicLog, music_report, phone_play
from xm5_desktop.windows_audio import WindowsAudio, duck_playback, music_info, MediaPlaybackType


class MusicTests(unittest.TestCase):
    def test_offline_checkpoint_sync_pause_and_handoff(self):
        db = sqlite3.connect(":memory:")
        self.addCleanup(db.close)
        log = MusicLog(db)
        track = dict(title="Song", artist="Artist", player="QQ 音乐", album="")
        for stamp in range(1000, 6500, 1000):
            log.sample("xm5", track, stamp)
        log.sample("xm5", None, 7000)
        log.sample("xm5", track, 50000)
        log.sample("xm5", None, 90000)
        send = Mock(return_value=True)
        log.connect("xm5", 1000, send)
        row = send.call_args.kwargs["rows"][0]
        self.assertEqual((row["start"], row["end"]), (2000, 8000))
        self.assertIsNone(phone_play(row))
        phone = phone_play(dict(row, id="phone_" + "a"*36, start=6000, end=10000))
        log.save("xm5", [phone, phone, dict(phone, end=9000)])
        rows = log.read("xm5")
        self.assertEqual(len(rows), 2)
        self.assertEqual(log.read("other"), [])
        result, sources, recent = music_report(rows, 3000, 9000, str)
        self.assertEqual(result, "1 首 · 6000")
        self.assertIn("手机 · QQ 音乐   3000", sources)
        self.assertIn("电脑 · QQ 音乐   3000", sources)
        self.assertIn("Song · Artist", recent)

    def test_consecutive_lyric_corrections_show_one_recent_play(self):
        track = dict(title="歌名", artist="歌手", player="QQ 音乐", source="PHONE", album="")
        plays = [dict(track, id=str(i), start=i*1000, end=i*1000+1000) for i in range(3)]
        headline, _, recent = music_report(plays, 0, 3000, str)
        self.assertEqual(headline, "1 首 · 3000")
        self.assertEqual(recent.count("歌名"), 1)

    def test_qq_music_but_not_video(self):
        props = Mock(title="歌", artist="歌手", album_title="专辑", playback_type=MediaPlaybackType.MUSIC)
        self.assertEqual(music_info(props, "QQMusic.exe")["player"], "QQ 音乐")
        props.playback_type = MediaPlaybackType.VIDEO
        self.assertIsNone(music_info(props, "QQMusic.exe"))


class VoiceTests(unittest.TestCase):
    def test_second_message_queues_and_disconnect_does_not_revive_it(self):
        for reconnect in (False, True):
            audio = WindowsAudio(Mock())
            audio.allowed = True
            started, resume = threading.Event(), threading.Event()
            played = []

            def speak(text, mac, cancel):
                played.append(text)
                started.set()
                resume.wait(3)
                return not cancel.is_set()

            audio.speak = speak
            self.assertTrue(audio.announce("first", "A"))
            self.assertTrue(started.wait(2))
            self.assertTrue(audio.announce("next", "B"))
            self.assertFalse(audio.announce("first", "A"))
            if reconnect:
                audio.speech_cancel.set()
                self.assertTrue(audio.announce("new", "C"))
            resume.set()
            audio.speaker.join(3)
            self.assertEqual(played, ["A", "C" if reconnect else "B"])
            self.assertFalse(audio.speaking)
            audio.stop()

    def test_duck_restores_on_failure_and_respects_manual_change_and_mute(self):
        sessions = [Mock() for _ in range(3)]
        normal, manual, muted = [s.SimpleAudioVolume for s in sessions]
        for volume in (normal, manual, muted):
            volume.GetMute.return_value = volume is muted
        normal.GetMasterVolume.side_effect = [.75, .15]
        manual.GetMasterVolume.side_effect = [.6, .4]
        muted.GetMasterVolume.return_value = 1
        with patch("xm5_desktop.windows_audio.active_sessions", return_value=sessions):
            with self.assertRaises(RuntimeError):
                with duck_playback(Mock(), Mock()):
                    raise RuntimeError("WASAPI disconnected")
        self.assertAlmostEqual(normal.SetMasterVolume.call_args_list[0].args[0], .15)
        self.assertEqual(normal.SetMasterVolume.call_args.args[0], .75)
        self.assertEqual(manual.SetMasterVolume.call_count, 1)
        muted.SetMasterVolume.assert_not_called()
