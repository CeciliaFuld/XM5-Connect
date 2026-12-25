"""Pure-stdlib Windows Global Hotkey Manager (`ctypes` Win32 RegisterHotKey).

Zero pip dependencies. Registers system-wide shortcuts on Windows using
`user32.RegisterHotKey` / `user32.UnregisterHotKey` and pumps `WM_HOTKEY`
messages on a dedicated background thread, shutting down cleanly via
`PostThreadMessageW(thread_id, WM_QUIT, 0, 0)`.

Default XM5 Connect bindings:
  - Ctrl+Alt+N : 降噪 (Noise Canceling)
  - Ctrl+Alt+A : 环境声音 (Ambient Sound)
  - Ctrl+Alt+O : 关闭环境声控制 (Off)
  - Ctrl+Alt+H : 接管 / 交还耳机控制权 (PC <-> Phone)
"""

from __future__ import annotations

import ctypes
from ctypes import wintypes
import sys
import threading
import time
from dataclasses import dataclass
from typing import Any, Callable, Dict, List, Optional, Protocol, Tuple

from .sync_protocol import ControlHolder
from .v2_protocol import AmbientSoundMode

# Win32 Modifier & Message Constants
MOD_ALT = 0x0001
MOD_CONTROL = 0x0002
MOD_SHIFT = 0x0004
MOD_WIN = 0x0008
MOD_NOREPEAT = 0x4000

WM_QUIT = 0x0012
WM_HOTKEY = 0x0312

_MODIFIER_MAP: Dict[str, int] = {
    "ALT": MOD_ALT,
    "CTRL": MOD_CONTROL,
    "CONTROL": MOD_CONTROL,
    "SHIFT": MOD_SHIFT,
    "WIN": MOD_WIN,
    "META": MOD_WIN,
    "SUPER": MOD_WIN,
}


def parse_hotkey_spec(spec: str, norepeat: bool = True) -> Tuple[int, int]:
    """Parse a human-readable hotkey spec like 'Ctrl+Alt+N' into (modifiers, vk_code).

    Supports modifiers (Ctrl, Alt, Shift, Win) + keys A-Z, 0-9, F1-F12.
    """
    if not spec or not spec.strip():
        raise ValueError("Hotkey spec cannot be empty")
    parts = [p.strip().upper() for p in spec.split("+") if p.strip()]
    if len(parts) < 2:
        raise ValueError(f"Hotkey spec must include at least one modifier and one key: '{spec}'")

    modifiers = 0
    key_token: Optional[str] = None
    for part in parts:
        if part in _MODIFIER_MAP:
            modifiers |= _MODIFIER_MAP[part]
        else:
            if key_token is not None:
                raise ValueError(f"Multiple non-modifier keys in hotkey spec: '{spec}'")
            key_token = part

    if modifiers == 0 or key_token is None:
        raise ValueError(f"Invalid hotkey spec (need modifier + key): '{spec}'")

    if len(key_token) == 1 and ("A" <= key_token <= "Z" or "0" <= key_token <= "9"):
        vk = ord(key_token)
    elif key_token.startswith("F") and key_token[1:].isdigit():
        fn = int(key_token[1:])
        if 1 <= fn <= 12:
            vk = 0x70 + (fn - 1)  # VK_F1 = 0x70
        else:
            raise ValueError(f"Unsupported function key '{key_token}' in '{spec}'")
    else:
        raise ValueError(f"Unsupported key '{key_token}' in hotkey spec '{spec}'")

    if norepeat:
        modifiers |= MOD_NOREPEAT
    return modifiers, vk


@dataclass(frozen=True)
class HotkeyBinding:
    hotkey_id: int
    spec: str
    action_id: str
    label: str
    modifiers: int
    vk_code: int

    def to_dict(self) -> dict:
        return {
            "id": self.hotkey_id,
            "spec": self.spec,
            "action": self.action_id,
            "label": self.label,
        }


class HotkeyWin32Api(Protocol):
    """Minimal injectable Win32 API surface for RegisterHotKey message loop."""

    def register_hotkey(self, hotkey_id: int, modifiers: int, vk: int) -> bool: ...

    def unregister_hotkey(self, hotkey_id: int) -> bool: ...

    def get_current_thread_id(self) -> int: ...

    def get_message(self) -> Tuple[int, int, int]:
        """Blocking call returning (ret_code, message_id, wparam). ret_code <= 0 means WM_QUIT/error."""
        ...

    def post_quit(self, thread_id: int) -> bool: ...


class RealWin32HotkeyApi:
    """ctypes implementation backed by user32.dll & kernel32.dll."""

    def __init__(self) -> None:
        if sys.platform != "win32":
            raise RuntimeError("Win32 global hotkeys are only supported on Windows")
        self._user32 = ctypes.windll.user32
        self._kernel32 = ctypes.windll.kernel32
        self._user32.RegisterHotKey.argtypes = [wintypes.HWND, ctypes.c_int, wintypes.UINT, wintypes.UINT]
        self._user32.RegisterHotKey.restype = wintypes.BOOL
        self._user32.UnregisterHotKey.argtypes = [wintypes.HWND, ctypes.c_int]
        self._user32.UnregisterHotKey.restype = wintypes.BOOL
        self._user32.GetMessageW.argtypes = [ctypes.POINTER(wintypes.MSG), wintypes.HWND, wintypes.UINT, wintypes.UINT]
        self._user32.GetMessageW.restype = ctypes.c_int
        self._user32.PostThreadMessageW.argtypes = [wintypes.DWORD, wintypes.UINT, wintypes.WPARAM, wintypes.LPARAM]
        self._user32.PostThreadMessageW.restype = wintypes.BOOL
        self._kernel32.GetCurrentThreadId.argtypes = []
        self._kernel32.GetCurrentThreadId.restype = wintypes.DWORD

    def register_hotkey(self, hotkey_id: int, modifiers: int, vk: int) -> bool:
        return bool(self._user32.RegisterHotKey(None, int(hotkey_id), int(modifiers), int(vk)))

    def unregister_hotkey(self, hotkey_id: int) -> bool:
        return bool(self._user32.UnregisterHotKey(None, int(hotkey_id)))

    def get_current_thread_id(self) -> int:
        return int(self._kernel32.GetCurrentThreadId())

    def get_message(self) -> Tuple[int, int, int]:
        msg = wintypes.MSG()
        ret = int(self._user32.GetMessageW(ctypes.byref(msg), None, 0, 0))
        return ret, int(msg.message), int(msg.wParam)

    def post_quit(self, thread_id: int) -> bool:
        return bool(self._user32.PostThreadMessageW(int(thread_id), WM_QUIT, 0, 0))


class GlobalHotkeyManager:
    """Manages Windows global hotkeys in a background thread for XM5 Connect."""

    DEFAULT_SPECS: List[Tuple[str, str, str]] = [
        ("Ctrl+Alt+N", "nc", "降噪 (Noise Canceling)"),
        ("Ctrl+Alt+A", "amb", "环境声音 (Ambient Sound)"),
        ("Ctrl+Alt+O", "off", "关闭环境声音控制 (Off)"),
        ("Ctrl+Alt+H", "handoff", "接管 / 交还控制权 (PC ↔ 手机)"),
    ]

    def __init__(
        self,
        controller: Any,
        api: Optional[HotkeyWin32Api] = None,
        on_trigger: Optional[Callable[[HotkeyBinding, str], None]] = None,
        dispatch: Optional[Callable[[str], None]] = None,
        specs: Optional[List[Tuple[str, str, str]]] = None,
    ) -> None:
        self._controller = controller
        self._api = api
        self._on_trigger = on_trigger
        self._dispatch = dispatch
        self._lock = threading.RLock()
        self._bindings: Dict[int, HotkeyBinding] = {}
        self._registered_ids: List[int] = []
        self._failed_specs: List[str] = []
        self._thread: Optional[threading.Thread] = None
        self._thread_id: Optional[int] = None
        self._ready_event = threading.Event()
        self._active = False
        self._enabled = False
        self._last_error = ""
        self._trigger_count = 0
        self._last_triggered = ""

        for idx, (spec, action_id, label) in enumerate(specs or self.DEFAULT_SPECS, start=1):
            mods, vk = parse_hotkey_spec(spec)
            self._bindings[idx] = HotkeyBinding(
                hotkey_id=idx,
                spec=spec,
                action_id=action_id,
                label=label,
                modifiers=mods,
                vk_code=vk,
            )

    @property
    def is_active(self) -> bool:
        with self._lock:
            return self._active

    def start(self, timeout: float = 2.0) -> bool:
        """Start the Win32 hotkey message loop thread and register all default hotkeys."""
        with self._lock:
            if self._active:
                return True
            self._enabled = True
            self._last_error = ""
            self._registered_ids.clear()
            self._failed_specs.clear()
            self._ready_event.clear()

        if self._api is None:
            if sys.platform != "win32":
                with self._lock:
                    self._last_error = "Global hotkeys require Windows"
                return False
            try:
                self._api = RealWin32HotkeyApi()
            except Exception as exc:
                with self._lock:
                    self._last_error = str(exc)
                return False

        self._thread = threading.Thread(
            target=self._run_loop,
            name="xm5-win32-hotkeys",
            daemon=True,
        )
        self._thread.start()
        self._ready_event.wait(timeout=timeout)
        with self._lock:
            return self._active and len(self._registered_ids) > 0

    def stop(self) -> None:
        """Stop the message loop cleanly and unregister all hotkeys."""
        with self._lock:
            tid = self._thread_id
            api = self._api
            thread = self._thread
        if api is not None and tid is not None:
            try:
                api.post_quit(tid)
            except Exception:
                pass
        if thread is not None and thread.is_alive() and thread is not threading.current_thread():
            thread.join(timeout=2.0)
        with self._lock:
            self._active = False
            self._thread_id = None
            self._thread = None

    def dispatch_hotkey_id(self, hotkey_id: int) -> Tuple[bool, str]:
        """Execute the XM5 action associated with `hotkey_id`."""
        binding = self._bindings.get(hotkey_id)
        if binding is None:
            return False, f"Unknown hotkey id {hotkey_id}"

        ctrl = self._controller
        st = ctrl.backend.get_state()
        if binding.action_id == "nc":
            ok, msg = ctrl.set_ambient_sound(
                AmbientSoundMode.NOISE_CANCELING, st.ambient_sound_level, st.focus_on_voice
            )
        elif binding.action_id == "amb":
            ok, msg = ctrl.set_ambient_sound(
                AmbientSoundMode.AMBIENT_SOUND, st.ambient_sound_level, st.focus_on_voice
            )
        elif binding.action_id == "off":
            ok, msg = ctrl.set_ambient_sound(
                AmbientSoundMode.OFF, st.ambient_sound_level, st.focus_on_voice
            )
        elif binding.action_id == "handoff":
            nxt = ControlHolder.PHONE if ctrl.control_holder == ControlHolder.PC else ControlHolder.PC
            ok, msg = ctrl.request_control_handoff(nxt, reason="global_hotkey")
        else:
            ok, msg = False, f"Unsupported action {binding.action_id}"

        with self._lock:
            self._trigger_count += 1
            self._last_triggered = f"{binding.spec} -> {binding.label}"
        if self._on_trigger:
            try:
                self._on_trigger(binding, msg)
            except Exception:
                pass
        return ok, msg

    def _run_loop(self) -> None:
        assert self._api is not None
        api = self._api
        registered: List[int] = []
        failed: List[str] = []
        try:
            tid = api.get_current_thread_id()
            for hk_id, binding in self._bindings.items():
                if api.register_hotkey(hk_id, binding.modifiers, binding.vk_code):
                    registered.append(hk_id)
                else:
                    failed.append(binding.spec)

            with self._lock:
                self._thread_id = tid
                self._registered_ids = list(registered)
                self._failed_specs = list(failed)
                self._active = len(registered) > 0
                if failed:
                    self._last_error = f"部分快捷键被其他程序占用: {', '.join(failed)}"
            self._ready_event.set()

            if not registered:
                return

            while True:
                ret, msg_id, wparam = api.get_message()
                if ret <= 0 or msg_id == WM_QUIT:
                    break
                if msg_id == WM_HOTKEY:
                    if self._dispatch is None:
                        self.dispatch_hotkey_id(int(wparam))
                    else:
                        self._dispatch(self._bindings[int(wparam)].action_id)
        except Exception as exc:
            with self._lock:
                self._last_error = str(exc)
            self._ready_event.set()
        finally:
            for hk_id in registered:
                try:
                    api.unregister_hotkey(hk_id)
                except Exception:
                    pass
            with self._lock:
                self._active = False
                self._registered_ids = []
                self._thread_id = None

    def status_dict(self) -> Dict[str, Any]:
        with self._lock:
            reg_set = set(self._registered_ids)
            return {
                "enabled": self._enabled,
                "active": self._active,
                "supported": sys.platform == "win32",
                "registeredCount": len(self._registered_ids),
                "totalBindings": len(self._bindings),
                "failedSpecs": list(self._failed_specs),
                "triggerCount": self._trigger_count,
                "lastTriggered": self._last_triggered,
                "lastError": self._last_error,
                "bindings": [
                    {**b.to_dict(), "registered": b.hotkey_id in reg_set}
                    for b in self._bindings.values()
                ],
            }
