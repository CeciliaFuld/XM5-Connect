import asyncio
import json
import sqlite3
import threading
import unittest
from unittest.mock import AsyncMock, Mock, call, patch

from xm5_desktop.music import MusicLog, music_report, music_summary, phone_play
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

    def test_recent_joins_only_adjacent_short_interruptions_and_omits_gaps(self):
        track = dict(title="Song", artist="Artist", player="QQ 音乐", source="PC", album="")
        intervals = [(1000, 48000), (51000, 166000), (168000, 195000), (225001, 230001)]
        plays = [dict(track, id=str(i), start=a, end=b) for i, (a, b) in enumerate(intervals)]
        _, _, _, songs, _, recent = music_summary(plays, 0, 240000)
        self.assertEqual(sum(songs.values()), 194000)
        self.assertEqual([(p["start"], p["time"]) for p in recent], [(225001, 5000), (1000, 189000)])
        for change in ({"source": "PHONE"}, {"player": "Spotify"}, {"album": "Live"}, {"title": "B"}):
            split = [plays[0], dict(plays[1], **change), plays[2]]
            self.assertEqual(len(music_summary(split, 0, 240000)[-1]), 3)

    def test_potplayer_not_recorded_reported_or_synced_even_as_music(self):
        props = Mock(title="PotPlayer", artist="Artist", album_title="", playback_type=MediaPlaybackType.MUSIC)
        for app in ("PotPlayerMini64", "Daum PotPlayer", "PotPlayer (64 bit)",
                    r"C:\Video\PotPlayerMini.EXE", "app!PotPlayer64.exe"):
            self.assertIsNone(music_info(props, app))
        for app in ("NotPotPlayer.exe", "PotPlayerRadio.exe", "QQMusic.exe"):
            self.assertEqual(music_info(props, app)["title"], "PotPlayer")
        db = sqlite3.connect(":memory:")
        self.addCleanup(db.close)
        log = MusicLog(db)
        song = dict(id="a", source="PC", start=1000, end=9000, title="Song",
                    player="QQ 音乐", artist="Artist", album="")
        video = dict(song, id="b", start=2000, title="Video", player="PotPlayerMini64")
        db.execute("INSERT INTO music VALUES(?,?,?,?)", ("xm5", "b", 9000, json.dumps(video)))
        log.save("xm5", [song, dict(video, id="c", source="PHONE")])
        self.assertEqual(log.read("xm5"), [song])
        send = Mock(return_value=True)
        log.connect("xm5", 0, send)
        self.assertEqual([p["id"] for p in send.call_args.kwargs["rows"]], ["a"])
        log.sample("xm5", video, 10000)
        log.sample("xm5", None, 11000)
        self.assertEqual(db.execute("SELECT count(*) FROM music").fetchone(), (2,))
        headline, _, recent = music_report([song, video], 0, 10000, str)
        self.assertEqual(headline, "1 首 · 8000")
        self.assertNotIn("Video", recent)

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
        sessions = [Mock(InstanceIdentifier=f"session-{i}") for i in range(3)]
        normal, manual, muted = [s.SimpleAudioVolume for s in sessions]
        for volume in (normal, manual, muted):
            volume.GetMute.return_value = volume is muted
        normal.GetMasterVolume.side_effect = [.75, .15]
        manual.GetMasterVolume.side_effect = [.6, .4]
        muted.GetMasterVolume.return_value = 1
        emit = Mock()
        with patch("xm5_desktop.windows_audio.active_sessions", return_value=sessions):
            for session in sessions:
                with self.assertRaises(RuntimeError):
                    with duck_playback(Mock(), emit, session.InstanceIdentifier):
                        raise RuntimeError("WASAPI disconnected")
        self.assertAlmostEqual(normal.SetMasterVolume.call_args_list[0].args[0], .15)
        self.assertEqual(normal.SetMasterVolume.call_args.args[0], .75)
        self.assertEqual(manual.SetMasterVolume.call_count, 1)
        muted.SetMasterVolume.assert_not_called()
        self.assertEqual(emit.call_args_list, [
            call("audioLog", "audio music-duck 75% -> 15%"),
            call("audioLog", "audio music-restore 15% -> 75%"),
            call("audioLog", "audio music-duck 60% -> 12%"),
        ])

    def test_duck_only_the_recently_audible_recognized_music_session(self):
        audio = WindowsAudio(Mock())
        game, music, call_audio = [Mock(InstanceIdentifier=key) for key in ("game", "music", "call")]
        music.SimpleAudioVolume.GetMasterVolume.side_effect = [.5, .1]
        music.SimpleAudioVolume.GetMute.return_value = False
        with patch("xm5_desktop.windows_audio.active_sessions", return_value=[game, music, call_audio]):
            for app in ("Overwatch.exe", "Discord.exe", "msedge.exe", "PotPlayerMini64.exe", "unknown.exe"):
                audio.remember_music_session("xm5", app, game)
                self.assertIsNone(audio.duck_target("xm5"))
                with duck_playback(Mock(), audio.emit, audio.duck_target("xm5")):
                    pass
            with patch("xm5_desktop.windows_audio.time.monotonic", return_value=10):
                audio.remember_music_session("xm5", r"C:\Music\QQMusic.EXE", music)
                self.assertIsNone(audio.duck_target("other"))
                with duck_playback(Mock(), audio.emit, audio.duck_target("xm5")):
                    pass
            with patch("xm5_desktop.windows_audio.time.monotonic", return_value=12):
                self.assertIsNone(audio.duck_target("xm5"))
        self.assertEqual(music.SimpleAudioVolume.SetMasterVolume.call_count, 2)
        game.SimpleAudioVolume.SetMasterVolume.assert_not_called()
        call_audio.SimpleAudioVolume.SetMasterVolume.assert_not_called()

    def test_volume_diagnostics_and_endpoint_switch(self):
        for switched in (False, True):
            audio = WindowsAudio(Mock())
            audio.mac = "xm5"
            audio.command("volume", 32)
            audio.done.is_set = Mock(side_effect=[False, True])
            endpoint = Mock(id="audio")
            volume = endpoint.EndpointVolume
            volume.GetMasterVolumeLevelScalar.side_effect = [.2, .2, .32, .32]
            endpoint._dev.Activate.return_value.QueryInterface.return_value.GetPeakValue.return_value = 0
            manager = Mock()
            manager.get_current_session.return_value = None
            manager.get_sessions.return_value = []
            current = Mock(id="different") if switched else endpoint
            with patch("xm5_desktop.windows_audio.endpoint_for", side_effect=[endpoint, current]), \
                    patch("xm5_desktop.windows_audio.GlobalSystemMediaTransportControlsSessionManager") as smtc, \
                    patch("xm5_desktop.windows_audio.asyncio.sleep", new_callable=AsyncMock):
                smtc.request_async = AsyncMock(return_value=manager)
                asyncio.run(audio.monitor())
            logs = [msg for msg in audio.emit.call_args_list if msg.args[0] == "audioLog"]
            if switched:
                volume.SetMasterVolumeLevelScalar.assert_not_called()
                self.assertEqual(logs, [])
            else:
                volume.SetMasterVolumeLevelScalar.assert_called_once_with(.32, None)
                self.assertEqual(logs, [
                    call("audioLog", "audio app-write 20% -> 32%"),
                    call("audioLog", "audio master 20% -> 32%"),
                ])
                audio.read_master("xm5", volume)
                self.assertEqual(len([msg for msg in audio.emit.call_args_list if msg.args[0] == "audioLog"]), 2)
