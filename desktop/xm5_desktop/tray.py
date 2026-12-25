"""Optional Windows System Tray integration & global hotkey reference for XM5 Connect.

Uses `pystray` + `Pillow` when installed; degrades gracefully when absent so the
desktop companion still runs cleanly on pure Python 3.13 stdlib.
"""

from __future__ import annotations

import threading
import webbrowser
from typing import Callable, Optional

from .bt_client import CompanionController
from .sync_protocol import ControlHolder
from .v2_protocol import AmbientSoundMode

try:
    import pystray  # type: ignore
    from PIL import Image, ImageDraw  # type: ignore

    HAS_PYSTRAY = True
except Exception:
    HAS_PYSTRAY = False


DEFAULT_HOTKEY_HINTS = {
    "Ctrl+Alt+N": "切换至 降噪 (Noise Canceling)",
    "Ctrl+Alt+A": "切换至 环境声音 (Ambient Sound)",
    "Ctrl+Alt+O": "关闭环境声音控制 (Off)",
    "Ctrl+Alt+H": "接管 / 交还 耳机控制权 (PC ↔ Phone)",
}


def _create_sony_blue_icon():
    img = Image.new("RGBA", (64, 64), (18, 18, 18, 255))
    draw = ImageDraw.Draw(img)
    draw.ellipse((6, 6, 58, 58), fill=(35, 35, 37, 255), outline=(76, 141, 246, 255), width=4)
    # Minimalist headphone arc + earcups
    draw.arc((16, 14, 48, 46), start=180, end=360, fill=(242, 242, 245, 255), width=4)
    draw.rounded_rectangle((14, 30, 23, 47), radius=4, fill=(76, 141, 246, 255))
    draw.rounded_rectangle((41, 30, 50, 47), radius=4, fill=(76, 141, 246, 255))
    return img


class SystemTrayManager:
    """Optional Windows notification-area tray icon for quick XM5 toggles."""

    def __init__(
        self,
        controller: CompanionController,
        dashboard_url: str = "http://127.0.0.1:18555",
        on_quit: Optional[Callable[[], None]] = None,
    ) -> None:
        self._controller = controller
        self._dashboard_url = dashboard_url
        self._on_quit = on_quit
        self._icon = None
        self._thread: Optional[threading.Thread] = None

    @staticmethod
    def is_available() -> bool:
        return HAS_PYSTRAY

    def start(self) -> bool:
        if not HAS_PYSTRAY:
            return False

        def open_dash(_icon, _item):
            webbrowser.open(self._dashboard_url)

        def set_nc(_icon, _item):
            st = self._controller.backend.get_state()
            self._controller.set_ambient_sound(
                AmbientSoundMode.NOISE_CANCELING, st.ambient_sound_level, st.focus_on_voice
            )

        def set_amb(_icon, _item):
            st = self._controller.backend.get_state()
            self._controller.set_ambient_sound(
                AmbientSoundMode.AMBIENT_SOUND, st.ambient_sound_level, st.focus_on_voice
            )

        def set_off(_icon, _item):
            st = self._controller.backend.get_state()
            self._controller.set_ambient_sound(
                AmbientSoundMode.OFF, st.ambient_sound_level, st.focus_on_voice
            )

        def toggle_control(_icon, _item):
            nxt = (
                ControlHolder.PHONE
                if self._controller.control_holder == ControlHolder.PC
                else ControlHolder.PC
            )
            self._controller.request_control_handoff(nxt, reason="tray_toggle")

        def toggle_tts(_icon, _item):
            cfg = self._controller.voice.config
            self._controller.voice.update_config(enabled=not cfg.enabled)

        def do_quit(icon, _item):
            icon.stop()
            if self._on_quit:
                self._on_quit()

        menu = pystray.Menu(
            pystray.MenuItem("打开 XM5 Connect 控制台", open_dash, default=True),
            pystray.Menu.SEPARATOR,
            pystray.MenuItem("降噪 (NC)", set_nc),
            pystray.MenuItem("环境声音 (AMB)", set_amb),
            pystray.MenuItem("关闭环境声控制 (Off)", set_off),
            pystray.Menu.SEPARATOR,
            pystray.MenuItem("切换控制权 (PC ↔ 手机)", toggle_control),
            pystray.MenuItem("切换电脑语音播报 (TTS)", toggle_tts),
            pystray.Menu.SEPARATOR,
            pystray.MenuItem("退出", do_quit),
        )
        self._icon = pystray.Icon("XM5Connect", _create_sony_blue_icon(), "XM5 Connect (WH-1000XM5)", menu)
        self._thread = threading.Thread(target=self._icon.run, name="xm5-tray", daemon=True)
        self._thread.start()
        return True

    def stop(self) -> None:
        if self._icon is not None:
            try:
                self._icon.stop()
            except Exception:
                pass
            self._icon = None
