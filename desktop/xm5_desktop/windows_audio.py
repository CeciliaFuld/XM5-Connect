"""Local Windows media session and XM5-only speech output."""
import asyncio
from collections import deque
from comtypes import COMError
from contextlib import contextmanager
import io
import os
import queue
import threading
import time
import wave

import comtypes
import psutil
from pycaw.pycaw import AudioSession, AudioUtilities, IAudioSessionControl2
from winrt.windows.media import MediaPlaybackType
from pycaw.api.endpointvolume import IAudioMeterInformation
from winrt.windows.media.control import (
    GlobalSystemMediaTransportControlsSessionManager,
    GlobalSystemMediaTransportControlsSessionPlaybackStatus as Playback,
)
from winrt.windows.media.speechsynthesis import SpeechSynthesizer
from winrt.windows.storage.streams import DataReader
from .artwork import cover_key, read_thumbnail
from .music import is_potplayer
from .bluetooth_audio import matches_headset, restore_audio

ACTIONS = {"toggle": "try_toggle_play_pause_async", "prev": "try_skip_previous_async",
           "next": "try_skip_next_async"}
MUSIC_PLAYERS = {"qqmusic": "QQ 音乐", "cloudmusic": "网易云音乐",
                 "spotify": "Spotify", "kugou": "酷狗音乐"}


def endpoint_for(mac):
    device = AudioUtilities.GetSpeakers()
    return device if matches_headset(device, mac) else None


async def synthesize(text):
    with SpeechSynthesizer() as voice:
        chinese = next((v for v in SpeechSynthesizer.all_voices if v.language == "zh-CN"), None)
        if chinese:
            voice.voice = chinese
        with await voice.synthesize_text_to_stream_async(text) as stream:
            reader = DataReader(stream)
            await reader.load_async(stream.size)
            data = bytearray(stream.size)
            reader.read_bytes(data)
    return wave.open(io.BytesIO(data))


def active_sessions(device):
    # Enumerate the verified endpoint itself. The default may change mid-utterance.
    enumerator = device.AudioSessionManager.GetSessionEnumerator()
    for index in range(enumerator.GetCount()):
        try:
            control = enumerator.GetSession(index).QueryInterface(IAudioSessionControl2)
            session = AudioSession(control)
            if session.State == 1 and session.ProcessId not in (0, os.getpid()):
                yield session
        except (COMError, OSError, AttributeError):
            continue


@contextmanager
def duck_playback(device, emit, music_session):
    # Session IDs, unlike COM controls, can be passed to the speech thread.
    # Never attenuate all active endpoint sessions, especially games or calls.
    if not music_session:
        yield
        return
    changes = []
    try:
        try:
            for session in active_sessions(device):
                try:
                    if session.InstanceIdentifier != music_session:
                        continue
                    volume = session.SimpleAudioVolume
                    before = volume.GetMasterVolume()
                    if before <= 0 or volume.GetMute():
                        continue
                    lowered = before * 0.20
                    volume.SetMasterVolume(lowered, None)
                    changes.append((volume, before, lowered))
                    emit("audioLog", f"audio music-duck {before:.0%} -> {lowered:.0%}")
                    break
                except (COMError, OSError, AttributeError):
                    emit("audioError", "有应用不支持临时降低音量")
        except (COMError, OSError, AttributeError):
            emit("audioError", "无法读取应用音量，继续播报")
        yield
    finally:
        for volume, before, lowered in reversed(changes):
            try:
                # Do not undo a manual mixer change or touch mute/master volume.
                if abs(volume.GetMasterVolume() - lowered) < 0.0001:
                    volume.SetMasterVolume(before, None)
                    emit("audioLog", f"audio music-restore {lowered:.0%} -> {before:.0%}")
            except (COMError, OSError):
                emit("audioError", "无法恢复应用音量，请检查 Windows 音量合成器")


def media_session(manager):
    current = manager.get_current_session()
    if current and current.get_playback_info().playback_status == Playback.PLAYING:
        return current, True
    for other in manager.get_sessions():
        if other.get_playback_info().playback_status == Playback.PLAYING:
            return other, True
    return current, False


def player_name(app):
    return app.rsplit("\\", 1)[-1].split("!")[-1].casefold().removesuffix(".exe")


def music_info(props, app):
    if is_potplayer(app):
        return None
    name = app.rsplit(chr(92), 1)[-1].split("!")[-1].removesuffix(".exe")
    player = MUSIC_PLAYERS.get(player_name(app))
    if not props.title.strip() or props.playback_type in (MediaPlaybackType.VIDEO, MediaPlaybackType.IMAGE):
        return None
    if not player and props.playback_type != MediaPlaybackType.MUSIC and not props.artist.strip():
        return None
    return dict(title=props.title.strip()[:120], artist=props.artist.strip()[:100],
                album=props.album_title.strip()[:100], player=(player or name or "Windows")[:64])


def audible_player_session(device, app):
    # Match the SMTC player to the XM5 mixer, not an unrelated sound on this PC.
    executable = app.rsplit(chr(92), 1)[-1].casefold()
    for session in active_sessions(device):
        try:
            process = session.Process
            if not process or process.name().casefold() != executable:
                continue
            if session.SimpleAudioVolume.GetMute() or session.SimpleAudioVolume.GetMasterVolume() <= 0:
                continue
            meter = session._ctl.QueryInterface(IAudioMeterInformation)
            if meter.GetPeakValue() > 0.0001:
                return session
        except (COMError, OSError, AttributeError, psutil.Error):
            continue
    return None


class WindowsAudio:
    def __init__(self, emit):
        self.emit = emit
        self.mac = ""
        self.commands = queue.Queue()
        self.done = threading.Event()
        self.speech_cancel = threading.Event()
        self.recent = deque(maxlen=128)
        self.pending = deque()
        self.lock = threading.Lock()
        self.speaking = False
        self.allowed = False
        self.worker = None
        self.speaker = None
        self.last_output = ("", 0)
        self.recovery_cancel = threading.Event()
        self.last_master = None
        self.music_session = None

    def start(self):
        self.worker = threading.Thread(target=self.run, daemon=True, name="XM5 Windows media")
        self.worker.start()

    def stop(self):
        self.done.set()
        self.recovery_cancel.set()
        self.speech_cancel.set()
        if self.worker:
            self.worker.join(3)
        if self.speaker:
            self.speaker.join(3)

    def quality_changing(self):
        if self.worker is None or self.done.is_set():
            return
        self.recovery_cancel.set()
        self.recovery_cancel = cancel = threading.Event()
        mac = self.mac
        last_mac, last_seen = self.last_output
        active = last_mac == mac and time.monotonic() - last_seen < 3

        def recover():
            comtypes.CoInitializeEx(0)
            try:
                if not restore_audio(mac, active, cancel) and not cancel.is_set():
                    self.emit("audioError", "电脑蓝牙音频未恢复，请在 Windows 蓝牙设置中连接 WH-1000XM5")
            finally:
                comtypes.CoUninitialize()

        threading.Thread(target=recover, daemon=True, name="XM5 audio reconnect").start()

    def command(self, action, value=None):
        if action in ACTIONS or action == "volume" and isinstance(value, int) and 0 <= value <= 100:
            self.commands.put((action, value, self.mac, time.monotonic()))

    def read_master(self, mac, volume):
        percent = round(100 * volume.GetMasterVolumeLevelScalar())
        if self.last_master is not None:
            previous_mac, previous = self.last_master
            if mac == previous_mac and percent != previous:
                self.emit("audioLog", f"audio master {previous}% -> {percent}%")
        self.last_master = mac, percent
        return percent

    def remember_music_session(self, mac, app, session):
        self.music_session = None
        if session is not None and player_name(app) in MUSIC_PLAYERS:
            try:
                self.music_session = mac, session.InstanceIdentifier, time.monotonic()
            except (COMError, OSError, AttributeError):
                pass  # Play the announcement without changing any application volume.

    def duck_target(self, mac):
        target = self.music_session
        if target and target[0] == mac and time.monotonic() - target[2] < 1.5:
            return target[1]
        return None

    def run(self):
        comtypes.CoInitializeEx(0)
        try:
            asyncio.run(self.monitor())
        finally:
            comtypes.CoUninitialize()

    async def monitor(self):
        manager = None
        last = None
        next_check = 0
        last_music = last_sound = 0
        last_warning = ""
        title, app, track = "", "", None
        next_title = 0
        thumb_key = None
        retry_thumb = 0
        thumb_task = None
        player_seen = 0
        while not self.done.is_set():
            now = time.monotonic()
            state = dict(output=False, playing=False, audible=False, volume=0, title="", track=None)
            try:
                mac = self.mac
                device = endpoint_for(mac)
                if device:
                    self.last_output = (mac, now)
                    volume = device.EndpointVolume
                    meter = device._dev.Activate(IAudioMeterInformation._iid_, comtypes.CLSCTX_ALL, None)
                    peak = meter.QueryInterface(IAudioMeterInformation).GetPeakValue()
                    if self.speaking and now - last_sound < 2:
                        last_sound = now
                    elif not self.speaking and peak > 0.0001:
                        last_sound = now
                    state.update(output=True, volume=self.read_master(mac, volume),
                                 audible=now - last_sound < 2)
                    # SMTC may disappear during a track change. Never cancel speech
                    # or withhold the endpoint heartbeat just because metadata failed.
                    session, playing = None, False
                    try:
                        if not manager:
                            manager = await asyncio.wait_for(
                                GlobalSystemMediaTransportControlsSessionManager.request_async(), .75)
                        session, playing = media_session(manager)
                        source = session.source_app_user_model_id if session else ""
                        if source != app or now >= next_title:
                            if source != app:
                                player_seen = 0
                            app, title, track = source, "", None
                            next_title = now + 1
                            if session:
                                props = await asyncio.wait_for(session.try_get_media_properties_async(), .65)
                                title = " · ".join(x for x in (props.title, props.artist) if x)[:150]
                                track = music_info(props, app)
                                if track and playing:
                                    key = cover_key(track)
                                    try:
                                        seconds = round(session.get_timeline_properties().end_time.total_seconds())
                                        if 0 < seconds < 86400:
                                            track["durationSec"] = seconds
                                    except (OSError, RuntimeError, AttributeError, ValueError):
                                        pass
                                    retry = (thumb_task and thumb_task.done() and not thumb_task.cancelled()
                                             and not thumb_task.result() and now >= retry_thumb)
                                    if (key != thumb_key or retry) and props.thumbnail:
                                        if thumb_task and not thumb_task.done():
                                            thumb_task.cancel()
                                        thumb_key = key
                                        retry_thumb = now + 15
                                        thumb_task = asyncio.create_task(read_thumbnail(props.thumbnail, key, self.emit))
                        if playing and track and not volume.GetMute() and state["volume"] > 0:
                            audible_session = audible_player_session(device, app)
                            self.remember_music_session(mac, app, audible_session)
                            if audible_session is not None:
                                player_seen = now
                            if now - player_seen < 1.5:
                                state["track"] = track
                        else:
                            player_seen = 0
                            self.music_session = None
                    except (COMError, OSError, RuntimeError, AttributeError, ValueError):
                        manager, title, track = None, "", None
                        self.music_session = None
                    if playing and state["audible"]:
                        last_music = now
                    state.update(playing=playing and now - last_music < 2, title=title)
                    if not self.commands.empty():
                        action, value, requested_mac, queued = self.commands.get_nowait()
                        if self.mac == mac == requested_mac and time.monotonic() - queued < 1.5:
                            if action == "volume":
                                # SMTC lookups above can outlive an output switch.
                                current = endpoint_for(mac)
                                if current and current.id == device.id:
                                    before = self.read_master(mac, volume)
                                    if before != value:
                                        volume.SetMasterVolumeLevelScalar(value / 100, None)
                                        self.emit("audioLog", f"audio app-write {before}% -> {value}%")
                                    state["volume"] = self.read_master(mac, volume)
                            elif not session or not await getattr(session, ACTIONS[action])():
                                self.emit("audioError", "当前 Windows 播放器不支持此操作")
                else:
                    self.speech_cancel.set()
                    last_music = last_sound = player_seen = 0
                    self.music_session = None
                    while not self.commands.empty():
                        self.commands.get_nowait()
                last_warning = ""
            except (COMError, OSError, RuntimeError, AttributeError, ValueError) as error:
                manager = None
                if str(error) != last_warning:
                    last_warning = str(error)
                    self.emit("audioError", "读取音频设备失败 · " + last_warning)
            if state != last or now >= next_check:
                self.emit("localAudio", state)
                last, next_check = state, now + 1
            await asyncio.sleep(.2)

    def announce(self, identifier, text):
        with self.lock:
            if not self.allowed or self.done.is_set() or not text or not identifier:
                return False
            # Old items retain their cancelled event, even after a rapid reconnect.
            if self.speech_cancel.is_set():
                self.pending.clear()
                self.speech_cancel = threading.Event()
            if identifier in self.recent or len(self.pending) >= 16:
                return False
            self.recent.append(identifier)
            self.pending.append((identifier, text, self.mac, self.speech_cancel, time.monotonic()))
            if not self.speaking:
                self.speaking = True
                self.speaker = threading.Thread(target=self.drain, daemon=True, name="XM5 speech")
                self.speaker.start()
            return True

    def drain(self):
        comtypes.CoInitializeEx(0)
        try:
            while True:
                with self.lock:
                    if not self.pending:
                        self.speaking = False
                        return
                    identifier, text, mac, cancel, queued = self.pending.popleft()
                success = False
                try:
                    if not cancel.is_set() and time.monotonic() - queued < 45:
                        success = self.speak(text, mac, cancel)
                    elif not cancel.is_set():
                        self.emit("audioError", "消息等待超过 45 秒，已跳过")
                except Exception as error:
                    self.emit("audioError", "播报失败 · " + type(error).__name__)
                self.emit("speechResult", dict(id=identifier, success=bool(success)))
        finally:
            comtypes.CoUninitialize()

    def speak(self, text, mac, cancel):
        import sounddevice as sd

        def cancelled():
            return cancel.is_set() or self.done.is_set() or not self.allowed or self.mac != mac

        with asyncio.run(synthesize(text)) as wav:
            device = endpoint_for(mac)
            if not device or cancelled():
                return False
            matches = [i for i, d in enumerate(sd.query_devices())
                       if d["name"] == device.FriendlyName and d["max_output_channels"]
                       and sd.query_hostapis(d["hostapi"])["name"] == "Windows WASAPI"]
            if len(matches) != 1:
                self.emit("audioError", "无法唯一确认耳机，已取消播报")
                return False
            with duck_playback(device, self.emit, self.duck_target(mac)):
                with sd.RawOutputStream(device=matches[0], samplerate=wav.getframerate(),
                                        dtype="int16", channels=wav.getnchannels(),
                                        extra_settings=sd.WasapiSettings(auto_convert=True)) as output:
                    # Let Bluetooth wake and let the mixer settle before the first word.
                    output.write(bytes(wav.getframerate() // 8 * wav.getnchannels() * 2))
                    while chunk := wav.readframes(1200):
                        if cancelled():
                            output.abort()
                            return False
                        output.write(chunk)
            self.emit("speechDone", "已在 XM5 播报")
            return True
