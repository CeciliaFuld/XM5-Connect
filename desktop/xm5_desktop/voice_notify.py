"""Zero-dependency Windows Speech voice notification engine for XM5 Connect.

Speaks forwarded Android phone notifications via Windows PowerShell
`System.Speech.Synthesis.SpeechSynthesizer` in a background worker thread,
passing text safely through stdin (never interpolated into a shell string).
Provides a clean mockable `speaker` callable for unit testing.
"""

from __future__ import annotations

import queue
import subprocess
import sys
import threading
from dataclasses import dataclass
from typing import Callable, Optional


POWERSHELL_TTS_SCRIPT = (
    "Add-Type -AssemblyName System.Speech; "
    "$text = [Console]::In.ReadToEnd(); "
    "if ([string]::IsNullOrWhiteSpace($text)) { exit 0 }; "
    "$s = New-Object System.Speech.Synthesis.SpeechSynthesizer; "
    "$s.Rate = [int]$env:XM5_TTS_RATE; "
    "$s.Volume = [int]$env:XM5_TTS_VOLUME; "
    "$s.Speak($text)"
)


def default_windows_speaker(text: str, rate: int = 1, volume: int = 90) -> bool:
    """Speak text asynchronously-safe via Windows System.Speech.Synthesis."""
    if sys.platform != "win32":
        return False
    env = dict(**__import__("os").environ)
    env["XM5_TTS_RATE"] = str(max(-10, min(10, int(rate))))
    env["XM5_TTS_VOLUME"] = str(max(0, min(100, int(volume))))
    creation_flags = getattr(subprocess, "CREATE_NO_WINDOW", 0)
    try:
        proc = subprocess.run(
            [
                "powershell.exe",
                "-NoProfile",
                "-NonInteractive",
                "-ExecutionPolicy",
                "Bypass",
                "-Command",
                POWERSHELL_TTS_SCRIPT,
            ],
            input=text,
            text=True,
            encoding="utf-8",
            capture_output=True,
            timeout=15,
            env=env,
            creationflags=creation_flags,
        )
        return proc.returncode == 0
    except Exception:
        return False


@dataclass
class VoiceNotifyConfig:
    enabled: bool = True
    only_when_pc_active: bool = True
    rate: int = 1  # -10..10
    volume: int = 90  # 0..100
    max_chars: int = 140

    def to_dict(self) -> dict:
        return {
            "ttsEnabled": self.enabled,
            "onlyWhenPcActive": self.only_when_pc_active,
            "rate": self.rate,
            "volume": self.volume,
            "maxChars": self.max_chars,
        }


class VoiceNotifier:
    """Non-blocking notification TTS queue for Windows."""

    def __init__(
        self,
        config: Optional[VoiceNotifyConfig] = None,
        speaker: Optional[Callable[[str, int, int], bool]] = None,
        start_worker: bool = True,
    ) -> None:
        self._config = config or VoiceNotifyConfig()
        self._speaker = speaker or default_windows_speaker
        self._lock = threading.RLock()
        self._queue: "queue.Queue[Optional[str]]" = queue.Queue(maxsize=32)
        self._stop_event = threading.Event()
        self._worker: Optional[threading.Thread] = None
        self._spoken_count = 0
        self._last_spoken = ""

        if start_worker:
            self._worker = threading.Thread(
                target=self._worker_loop,
                name="xm5-voice-notify",
                daemon=True,
            )
            self._worker.start()

    @property
    def config(self) -> VoiceNotifyConfig:
        with self._lock:
            return VoiceNotifyConfig(**self._config.__dict__)

    @property
    def spoken_count(self) -> int:
        with self._lock:
            return self._spoken_count

    @property
    def last_spoken(self) -> str:
        with self._lock:
            return self._last_spoken

    def update_config(
        self,
        enabled: Optional[bool] = None,
        only_when_pc_active: Optional[bool] = None,
        rate: Optional[int] = None,
        volume: Optional[int] = None,
    ) -> VoiceNotifyConfig:
        with self._lock:
            if enabled is not None:
                self._config.enabled = bool(enabled)
            if only_when_pc_active is not None:
                self._config.only_when_pc_active = bool(only_when_pc_active)
            if rate is not None:
                self._config.rate = max(-10, min(10, int(rate)))
            if volume is not None:
                self._config.volume = max(0, min(100, int(volume)))
            return VoiceNotifyConfig(**self._config.__dict__)

    def format_utterance(self, app: str, sender: str, text: str) -> str:
        clean_app = " ".join((app or "消息").split())
        clean_sender = " ".join((sender or "").split())
        clean_text = " ".join((text or "").split())
        if len(clean_text) > self._config.max_chars:
            clean_text = clean_text[: self._config.max_chars].rstrip() + "，以下省略"
        if clean_sender:
            return f"{clean_app}，{clean_sender}说：{clean_text}"
        return f"{clean_app}消息：{clean_text}"

    def announce(
        self,
        app: str,
        sender: str,
        text: str,
        *,
        pc_is_active_audio: bool = True,
        force: bool = False,
        synchronous: bool = False,
    ) -> bool:
        """Queue or synchronously speak a forwarded phone notification."""
        with self._lock:
            cfg = VoiceNotifyConfig(**self._config.__dict__)
        if not force:
            if not cfg.enabled:
                return False
            if cfg.only_when_pc_active and not pc_is_active_audio:
                return False

        utterance = self.format_utterance(app, sender, text)
        if synchronous or self._worker is None:
            return self._speak_now(utterance, cfg.rate, cfg.volume)

        try:
            self._queue.put_nowait(utterance)
            return True
        except queue.Full:
            return False

    def _speak_now(self, utterance: str, rate: int, volume: int) -> bool:
        ok = False
        try:
            ok = bool(self._speaker(utterance, rate, volume))
        except Exception:
            ok = False
        with self._lock:
            if ok:
                self._spoken_count += 1
                self._last_spoken = utterance
        return ok

    def _worker_loop(self) -> None:
        while not self._stop_event.is_set():
            try:
                item = self._queue.get(timeout=0.5)
            except queue.Empty:
                continue
            if item is None:
                break
            with self._lock:
                rate = self._config.rate
                volume = self._config.volume
            self._speak_now(item, rate, volume)
            self._queue.task_done()

    def stop(self) -> None:
        self._stop_event.set()
        try:
            self._queue.put_nowait(None)
        except queue.Full:
            pass
        if self._worker is not None and self._worker.is_alive():
            self._worker.join(timeout=2.0)
