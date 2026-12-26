"""Windows Classic Bluetooth RFCOMM backend, Demo simulator, and Companion Controller.

Supports:
1. `DemoHeadphoneBackend`: Full local WH-1000XM5 simulator exercising real V2
   command builders, `CommandWhitelist` enforcement, `V2FrameCodec` encoding,
   and hex protocol debug logging with zero Bluetooth hardware needed.
2. `WindowsRfcommBackend`: Native Windows Classic Bluetooth RFCOMM transport
   using Python stdlib `socket.AF_BLUETOOTH` / `socket.BTPROTO_RFCOMM`, with
   1-bit SEQ Stop-and-Wait ACK and mandatory `CommandWhitelist` gating.
3. `CompanionController`: Unified orchestrator connecting the local backend,
   LAN WebSocket sync (`ws://<phone-ip>:18556`), control-channel arbitration
   (`PHONE` vs `PC`), forwarded notification feed + Windows TTS, and listening
   session sync.
"""

from __future__ import annotations

import socket
import threading
import time
from abc import ABC, abstractmethod
from collections import deque
from dataclasses import dataclass, field
from typing import Any, Deque, Dict, List, Optional, Sequence, Tuple

from .sync_protocol import (
    ControlHandoffPayload,
    ControlHolder,
    ListeningSessionRecord,
    NotificationPayload,
    SessionSyncPayload,
    StateUpdatePayload,
    SyncEnvelope,
    now_ms,
)
from .v2_protocol import (
    AmbientSoundEvent,
    AmbientSoundMode,
    AudioCodec,
    AudioCodecEvent,
    BatteryStatusEvent,
    CommandWhitelist,
    ConnectionQualityEvent,
    ConnectionQualityMode,
    DATA_TYPE_ACK,
    DATA_TYPE_MDR_T1,
    DecodeSuccess,
    DseeEvent,
    EqPreset,
    EqualizerEvent,
    FirmwareVersionEvent,
    ModelNameEvent,
    MultipointDeviceInfo,
    MultipointDeviceListEvent,
    SpeakToChatConfigEvent,
    SpeakToChatDuration,
    SpeakToChatEnabledEvent,
    SpeakToChatSensitivity,
    V2Command,
    V2Frame,
    V2FrameCodec,
    WhitelistBlocked,
    Xm5V2Protocol,
    to_hex_string,
)
from .settings import QUERIES, REPLIES
from .voice_notify import VoiceNotifier
from .ws_client import LanSyncClient


# ---------------------------------------------------------------------------
# Live Headphone State & Protocol Log Models
# ---------------------------------------------------------------------------


@dataclass
class ProtocolLogEntry:
    id: int
    timestamp_ms: int
    direction: str  # "TX" | "RX" | "INFO" | "BLOCKED" | "ERROR"
    frame_type: str
    command_name: str
    raw_hex: str
    summary: str
    blocked_by_whitelist: bool = False

    def to_dict(self) -> dict:
        return {
            "id": self.id,
            "timestampMs": self.timestamp_ms,
            "direction": self.direction,
            "frameType": self.frame_type,
            "commandName": self.command_name,
            "rawHex": self.raw_hex,
            "summary": self.summary,
            "blockedByWhitelist": self.blocked_by_whitelist,
        }


@dataclass
class NotificationLogItem:
    id: int
    timestamp_ms: int
    app: str
    sender: str
    text: str
    spoken: bool

    def to_dict(self) -> dict:
        return {
            "id": self.id,
            "timestampMs": self.timestamp_ms,
            "app": self.app,
            "sender": self.sender,
            "text": self.text,
            "spoken": self.spoken,
        }


@dataclass
class HeadphoneState:
    device_name: str = "WH-1000XM5"
    firmware_version: str = "2.5.1"
    backend_mode: str = "DEMO"  # "DEMO" | "REAL_BLUETOOTH"
    connection_state: str = "DISCONNECTED"  # "CONNECTED" | "DISCONNECTED" | "CONNECTING" | "ERROR"
    battery_level: int = 86
    is_charging: bool = False
    codec: AudioCodec = AudioCodec.LDAC
    ambient_sound_mode: AmbientSoundMode = AmbientSoundMode.NOISE_CANCELING
    ambient_sound_level: int = 12
    focus_on_voice: bool = False
    eq_preset: EqPreset = EqPreset.MANUAL
    eq_bands: List[int] = field(default_factory=lambda: [1, 2, 1, 2, 3])
    clear_bass: int = 2
    dsee_extreme: bool = True
    speak_to_chat_enabled: bool = False
    speak_to_chat_sensitivity: SpeakToChatSensitivity = SpeakToChatSensitivity.AUTO
    speak_to_chat_duration: SpeakToChatDuration = SpeakToChatDuration.STANDARD_15S
    connection_quality_mode: ConnectionQualityMode = ConnectionQualityMode.SOUND_QUALITY
    multipoint_enabled: bool = True
    connected_devices: List[MultipointDeviceInfo] = field(default_factory=list)
    last_error: str = ""

    def to_sync_payload(self, control_holder: ControlHolder) -> StateUpdatePayload:
        return StateUpdatePayload(
            device_name=self.device_name,
            firmware_version=self.firmware_version,
            connection_state=self.connection_state,
            battery_level=self.battery_level,
            is_charging=self.is_charging,
            codec=self.codec.value,
            ambient_sound_mode=self.ambient_sound_mode.value,
            ambient_sound_level=self.ambient_sound_level,
            focus_on_voice=self.focus_on_voice,
            eq_preset=self.eq_preset.value,
            eq_bands=list(self.eq_bands),
            clear_bass=self.clear_bass,
            dsee_extreme=self.dsee_extreme,
            speak_to_chat_enabled=self.speak_to_chat_enabled,
            speak_to_chat_sensitivity=self.speak_to_chat_sensitivity.value,
            speak_to_chat_duration=self.speak_to_chat_duration.value,
            connection_quality_mode=self.connection_quality_mode.value,
            multipoint_enabled=self.multipoint_enabled,
            control_holder=control_holder,
            connected_devices=[d.to_dict() for d in self.connected_devices],
        )

    def to_dict(self) -> dict:
        return {
            "deviceName": self.device_name,
            "firmwareVersion": self.firmware_version,
            "backendMode": self.backend_mode,
            "connectionState": self.connection_state,
            "batteryLevel": self.battery_level,
            "isCharging": self.is_charging,
            "codec": self.codec.value,
            "ambientSoundMode": self.ambient_sound_mode.value,
            "ambientSoundLevel": self.ambient_sound_level,
            "focusOnVoice": self.focus_on_voice,
            "eqPreset": self.eq_preset.value,
            "eqBands": list(self.eq_bands),
            "clearBass": self.clear_bass,
            "dseeExtreme": self.dsee_extreme,
            "speakToChatEnabled": self.speak_to_chat_enabled,
            "speakToChatSensitivity": self.speak_to_chat_sensitivity.value,
            "speakToChatDuration": self.speak_to_chat_duration.value,
            "connectionQualityMode": self.connection_quality_mode.value,
            "multipointEnabled": self.multipoint_enabled,
            "connectedDevices": [d.to_dict() for d in self.connected_devices],
            "lastError": self.last_error,
        }


# ---------------------------------------------------------------------------
# Headphone Backend Interface
# ---------------------------------------------------------------------------


class HeadphoneBackend(ABC):
    """Abstract transport backend for WH-1000XM5 (Demo or Windows RFCOMM)."""

    def __init__(self) -> None:
        self._lock = threading.RLock()
        self._state = HeadphoneState()
        self._logs: Deque[ProtocolLogEntry] = deque(maxlen=150)
        self._log_seq = 0
        self._tx_seq = 0

    def get_state(self) -> HeadphoneState:
        with self._lock:
            return HeadphoneState(
                device_name=self._state.device_name,
                firmware_version=self._state.firmware_version,
                backend_mode=self._state.backend_mode,
                connection_state=self._state.connection_state,
                battery_level=self._state.battery_level,
                is_charging=self._state.is_charging,
                codec=self._state.codec,
                ambient_sound_mode=self._state.ambient_sound_mode,
                ambient_sound_level=self._state.ambient_sound_level,
                focus_on_voice=self._state.focus_on_voice,
                eq_preset=self._state.eq_preset,
                eq_bands=list(self._state.eq_bands),
                clear_bass=self._state.clear_bass,
                dsee_extreme=self._state.dsee_extreme,
                speak_to_chat_enabled=self._state.speak_to_chat_enabled,
                speak_to_chat_sensitivity=self._state.speak_to_chat_sensitivity,
                speak_to_chat_duration=self._state.speak_to_chat_duration,
                connection_quality_mode=self._state.connection_quality_mode,
                multipoint_enabled=self._state.multipoint_enabled,
                connected_devices=list(self._state.connected_devices),
                last_error=self._state.last_error,
            )

    def get_logs(self) -> List[ProtocolLogEntry]:
        with self._lock:
            return list(self._logs)

    def clear_logs(self) -> None:
        with self._lock:
            self._logs.clear()

    def _append_log(
        self,
        direction: str,
        frame_type: str,
        command_name: str,
        raw_hex: str,
        summary: str,
        blocked: bool = False,
    ) -> ProtocolLogEntry:
        with self._lock:
            self._log_seq += 1
            entry = ProtocolLogEntry(
                id=self._log_seq,
                timestamp_ms=now_ms(),
                direction=direction,
                frame_type=frame_type,
                command_name=command_name,
                raw_hex=raw_hex,
                summary=summary,
                blocked_by_whitelist=blocked,
            )
            self._logs.appendleft(entry)
            return entry

    def send_raw_checked(self, data_type: int, payload: bytes, name: str = "RAW", summary: str = "") -> Tuple[bool, str]:
        """Validate arbitrary outbound payload against CommandWhitelist before sending."""
        verdict = CommandWhitelist.validate_outbound(payload, data_type=data_type)
        if isinstance(verdict, WhitelistBlocked):
            self._append_log(
                direction="BLOCKED",
                frame_type=V2FrameCodec.data_type_label(data_type),
                command_name=verdict.command_name,
                raw_hex=to_hex_string(payload),
                summary=f"Whitelist blocked: {verdict.reason}",
                blocked=True,
            )
            return False, verdict.reason
        cmd = V2Command(data_type=data_type, payload=payload, name=name or verdict.command_name, summary=summary)
        return self._send_whitelisted_command(cmd)

    @abstractmethod
    def connect(self, address: Optional[str] = None, channel: Optional[int] = None) -> Tuple[bool, str]:
        ...

    @abstractmethod
    def disconnect(self) -> None:
        ...

    @abstractmethod
    def _send_whitelisted_command(self, command: V2Command) -> Tuple[bool, str]:
        ...

    def send_command(self, command: V2Command) -> Tuple[bool, str]:
        return self.send_raw_checked(command.data_type, command.payload, command.name, command.summary)

    def set_ambient_sound(
        self,
        mode: AmbientSoundMode,
        level: int = 12,
        focus_on_voice: bool = False,
    ) -> Tuple[bool, str]:
        return self.send_command(Xm5V2Protocol.set_ambient_sound(mode, level, focus_on_voice))

    def set_eq_preset(self, preset: EqPreset) -> Tuple[bool, str]:
        return self.send_command(Xm5V2Protocol.set_eq_preset(preset))

    def set_custom_eq(
        self,
        bands: Sequence[int],
        clear_bass: int,
        slot_preset: EqPreset = EqPreset.MANUAL,
    ) -> Tuple[bool, str]:
        return self.send_command(Xm5V2Protocol.set_custom_eq(bands, clear_bass, slot_preset))

    def set_dsee_extreme(self, enabled: bool) -> Tuple[bool, str]:
        return self.send_command(Xm5V2Protocol.set_dsee_extreme(enabled))

    def set_speak_to_chat(
        self,
        enabled: bool,
        sensitivity: Optional[SpeakToChatSensitivity] = None,
        duration: Optional[SpeakToChatDuration] = None,
    ) -> Tuple[bool, str]:
        ok, msg = self.send_command(Xm5V2Protocol.set_speak_to_chat_enabled(enabled))
        if ok and sensitivity is not None and duration is not None:
            return self.send_command(Xm5V2Protocol.set_speak_to_chat_config(sensitivity, duration))
        return ok, msg

    def set_connection_quality(self, mode: ConnectionQualityMode) -> Tuple[bool, str]:
        return self.send_command(Xm5V2Protocol.set_connection_quality(mode))

    def switch_active_audio_device(self, mac_address: str) -> Tuple[bool, str]:
        return self.send_command(Xm5V2Protocol.switch_active_audio_device(mac_address))

    def power_off(self) -> Tuple[bool, str]:
        return self.send_command(Xm5V2Protocol.power_off())

    def _apply_parsed_event(self, event: Any) -> None:
        with self._lock:
            if isinstance(event, ModelNameEvent):
                self._state.device_name = event.name
            elif isinstance(event, FirmwareVersionEvent):
                self._state.firmware_version = event.version
            elif isinstance(event, BatteryStatusEvent):
                self._state.battery_level = event.level
                self._state.is_charging = event.is_charging
            elif isinstance(event, AudioCodecEvent):
                self._state.codec = event.codec
            elif isinstance(event, AmbientSoundEvent):
                self._state.ambient_sound_mode = event.mode
                self._state.ambient_sound_level = event.level
                self._state.focus_on_voice = event.focus_on_voice
            elif isinstance(event, EqualizerEvent):
                self._state.eq_preset = event.preset
                self._state.eq_bands = list(event.bands)
                self._state.clear_bass = event.clear_bass
            elif isinstance(event, DseeEvent):
                self._state.dsee_extreme = event.enabled
            elif isinstance(event, ConnectionQualityEvent):
                self._state.connection_quality_mode = event.mode
            elif isinstance(event, SpeakToChatEnabledEvent):
                self._state.speak_to_chat_enabled = event.enabled
            elif isinstance(event, SpeakToChatConfigEvent):
                self._state.speak_to_chat_sensitivity = event.sensitivity
                self._state.speak_to_chat_duration = event.duration
            elif isinstance(event, MultipointDeviceListEvent):
                self._state.connected_devices = list(event.devices)


# ---------------------------------------------------------------------------
# 1. Demo Headphone Backend (Instant local WH-1000XM5 simulation)
# ---------------------------------------------------------------------------


class DemoHeadphoneBackend(HeadphoneBackend):
    """Virtual WH-1000XM5 backend with authentic V2 hex frames and whitelist checks."""

    def __init__(self, auto_connect: bool = True) -> None:
        super().__init__()
        self._state.backend_mode = "DEMO"
        self._state.connected_devices = [
            MultipointDeviceInfo("AA:BB:CC:11:22:01", "Windows 11 PC", True, True, False),
            MultipointDeviceInfo("AA:BB:CC:11:22:02", "realme GT6", True, False, False),
        ]
        if auto_connect:
            self.connect()

    def connect(self, address: Optional[str] = None, channel: Optional[int] = None) -> Tuple[bool, str]:
        with self._lock:
            self._state.connection_state = "CONNECTED"
            self._state.last_error = ""
        self._append_log(
            "INFO",
            "DEMO",
            "DEMO_CONNECTED",
            "",
            "Connected to virtual WH-1000XM5 (fw 2.5.1, V2 protocol)",
        )
        # Perform virtual V2 handshake log entries
        self.send_command(Xm5V2Protocol.get_protocol_info())
        self.send_command(Xm5V2Protocol.get_battery())
        self.send_command(Xm5V2Protocol.get_ambient_sound())
        return True, "Connected to Demo WH-1000XM5"

    def disconnect(self) -> None:
        with self._lock:
            self._state.connection_state = "DISCONNECTED"
        self._append_log("INFO", "DEMO", "DEMO_DISCONNECTED", "", "Disconnected virtual WH-1000XM5 RFCOMM session")

    def _send_whitelisted_command(self, command: V2Command) -> Tuple[bool, str]:
        with self._lock:
            if self._state.connection_state != "CONNECTED":
                return False, "Demo headphone is disconnected"
            seq = self._tx_seq
            self._tx_seq = V2FrameCodec.next_seq(self._tx_seq)

        frame = V2Frame(command.data_type, seq, command.payload)
        wire = V2FrameCodec.encode(frame)
        self._append_log(
            "TX",
            V2FrameCodec.data_type_label(command.data_type),
            command.name,
            to_hex_string(wire),
            command.summary,
        )

        # Simulate ACK + state mutation / reply frame
        ack_frame = V2FrameCodec.build_ack(seq)
        ack_wire = V2FrameCodec.encode(ack_frame)
        self._append_log(
            "RX",
            "ACK(0x01)",
            "ACK",
            to_hex_string(ack_wire),
            f"ACK seq={ack_frame.seq_num}",
        )
        self._simulate_reply(command)
        return True, "OK"

    def _simulate_reply(self, command: V2Command) -> None:
        p = command.payload
        if command.data_type == DATA_TYPE_MDR_T1 and p:
            cmd = p[0]
            if cmd == 0x68 and len(p) == 7:
                # Mirror as NCASM_NTFY_PARAM (0x69) and parse through real parser!
                ntfy = V2Frame(DATA_TYPE_MDR_T1, 0, bytes([0x69]) + p[1:])
                event = Xm5V2Protocol.parse_inbound(ntfy)
                if event:
                    self._apply_parsed_event(event)
                self._append_log("RX", "MDR_T1(0x0C)", "NCASM_NTFY_PARAM", to_hex_string(V2FrameCodec.encode(ntfy)), command.summary)
            elif cmd == 0x58 and len(p) >= 4:
                ntfy = V2Frame(DATA_TYPE_MDR_T1, 0, bytes([0x59]) + p[1:])
                event = Xm5V2Protocol.parse_inbound(ntfy)
                if event:
                    self._apply_parsed_event(event)
                self._append_log("RX", "MDR_T1(0x0C)", "EQEBB_NTFY_PARAM", to_hex_string(V2FrameCodec.encode(ntfy)), command.summary)
            elif cmd == 0xE8 and len(p) == 3:
                ntfy = V2Frame(DATA_TYPE_MDR_T1, 0, bytes([0xE9]) + p[1:])
                event = Xm5V2Protocol.parse_inbound(ntfy)
                if event:
                    self._apply_parsed_event(event)
            elif cmd == 0xF8 and len(p) >= 3 and p[1] == 0x0C:
                ntfy = V2Frame(DATA_TYPE_MDR_T1, 0, bytes([0xF9]) + p[1:])
                event = Xm5V2Protocol.parse_inbound(ntfy)
                if event:
                    self._apply_parsed_event(event)
            elif cmd == 0xFC and len(p) == 4 and p[1] == 0x0C:
                ntfy = V2Frame(DATA_TYPE_MDR_T1, 0, bytes([0xFD]) + p[1:])
                event = Xm5V2Protocol.parse_inbound(ntfy)
                if event:
                    self._apply_parsed_event(event)
            elif cmd == 0x24 and p == b"\x24\x03\x01":
                with self._lock:
                    self._state.connection_state = "DISCONNECTED"
                self._append_log("INFO", "DEMO", "POWER_OFF", "", "Virtual WH-1000XM5 powered off")
        elif command.data_type == V2FrameCodec.DATA_TYPE_MDR_T2 and len(p) == 19 and p[0] == 0x3C and p[1] == 0x01:
            target_mac = p[2:].decode("ascii", errors="replace").upper()
            with self._lock:
                updated = []
                for dev in self._state.connected_devices:
                    updated.append(
                        MultipointDeviceInfo(
                            mac_address=dev.mac_address,
                            name=dev.name,
                            is_connected=dev.is_connected,
                            is_playing_audio=(dev.mac_address.upper() == target_mac),
                            is_locked=dev.is_locked,
                        )
                    )
                self._state.connected_devices = updated


# ---------------------------------------------------------------------------
# 2. Windows Classic Bluetooth RFCOMM Backend (stdlib AF_BLUETOOTH)
# ---------------------------------------------------------------------------


class WindowsRfcommBackend(HeadphoneBackend):
    """Real Windows Classic Bluetooth RFCOMM client using stdlib socket.AF_BLUETOOTH."""

    def __init__(self) -> None:
        super().__init__()
        self._state.backend_mode = "REAL_BLUETOOTH"
        self._sock: Optional[socket.socket] = None
        self._dialing: Optional[socket.socket] = None
        self._stop_event = threading.Event()
        self._reader_thread: Optional[threading.Thread] = None
        self._command_lock = threading.RLock()
        self.generation = 0
        self.received = {}
        self._wire_lock = threading.Lock()
        self.observation = None
        self._address = ""
        self._control_opened_at = None
        self.last_closed_control = None
        self._playing = None
        self._slot = None
        self._reports = {}
        self._report_changed = threading.Condition(self._lock)
        self._waiting_for = None
        self._ambient_reply = threading.Event()
        self._ack_event = threading.Event()
        self._expected_ack_seq: Optional[int] = None
        self._decoder = V2FrameCodec.StreamDecoder()

    @staticmethod
    def is_supported() -> bool:
        return hasattr(socket, "AF_BLUETOOTH") and hasattr(socket, "BTPROTO_RFCOMM")

    @staticmethod
    def _sony_channel(address: str) -> int:
        import winreg

        mac = address.replace(":", "").upper()
        if len(mac) != 12 or any(c not in "0123456789ABCDEF" for c in mac):
            raise ValueError("Invalid Bluetooth MAC address")
        path = rf"SYSTEM\CurrentControlSet\Services\BTHPORT\Parameters\Devices\{mac}\CachedServices"
        # Sony V2 service class followed by L2CAP and the RFCOMM uint8 channel.
        service = bytes.fromhex("09 0001 3511 1C 956C7B26 D49A 4BA8 B03F B17D393CB6E2")
        protocol = bytes.fromhex("09 0004 350C 3503 19 0100 3505 19 0003 08")
        with winreg.OpenKey(winreg.HKEY_LOCAL_MACHINE, path) as key:
            for index in range(winreg.QueryInfoKey(key)[1]):
                _, record, kind = winreg.EnumValue(key, index)
                if kind == winreg.REG_BINARY and service in record:
                    _, _, tail = record.partition(protocol)
                    if tail and 1 <= tail[0] <= 30:
                        return tail[0]
        raise OSError("Sony V2 service missing from Windows cache. Specify --bt-channel.")

    def connect(self, address: Optional[str] = None, channel: Optional[int] = None,
                *, essentials_only: bool = False) -> Tuple[bool, str]:
        if not self.is_supported():
            msg = "Python build does not expose socket.AF_BLUETOOTH / BTPROTO_RFCOMM"
            with self._lock:
                self._state.connection_state = "ERROR"
                self._state.last_error = msg
            self._append_log("ERROR", "RFCOMM", "BT_UNSUPPORTED", "", msg)
            return False, msg

        if not address:
            msg = "Bluetooth MAC address is required (e.g. AA:BB:CC:DD:EE:FF)"
            with self._lock:
                self._state.connection_state = "ERROR"
                self._state.last_error = msg
            return False, msg

        self.disconnect()
        with self._lock:
            attempt = self.generation
            self._state.connection_state = "CONNECTING"
            self._state.last_error = ""

        sock = None
        try:
            if channel is None:
                channel = self._sony_channel(address.strip())
            af_bt = getattr(socket, "AF_BLUETOOTH")
            btproto = getattr(socket, "BTPROTO_RFCOMM")
            sock = socket.socket(af_bt, socket.SOCK_STREAM, btproto)
            with self._lock:
                if attempt != self.generation:
                    sock.close()
                    return False, "连接已取消"
                self._dialing = sock
            sock.settimeout(6.0)
            sock.connect((address.strip().upper(), int(channel)))
            sock.settimeout(0.6)
        except (OSError, ValueError) as exc:
            if sock is not None:
                sock.close()
            msg = f"RFCOMM connect to {address} (ch {channel}) failed: {exc}"
            with self._lock:
                if attempt != self.generation:
                    return False, "连接已取消"
                self._dialing = None
                self._state.connection_state = "ERROR"
                self._state.last_error = msg
            self._append_log("ERROR", "RFCOMM", "CONNECT_FAILED", "", msg)
            return False, msg

        with self._lock:
            if attempt != self.generation:
                sock.close()
                return False, "连接已取消"
            self._dialing = None
            self._address = address.upper()
            self._control_opened_at = time.monotonic()
            self._playing = None
            self._slot = None
            self._reports.clear()
            self.received.clear()
            self.generation += 1
            self._sock = sock
            self._state.connection_state = "CONNECTED"
            self._stop_event.clear()
            self._decoder = V2FrameCodec.StreamDecoder()
            self._tx_seq = 0

        self._append_log("INFO", "RFCOMM", "CONNECTED", "", f"Connected RFCOMM {address} ch={channel}")
        self._reader_thread = threading.Thread(target=self._reader_loop, args=(sock, self._decoder), name="xm5-rfcomm-rx", daemon=True)
        self._reader_thread.start()

        # The XM5 may accept RFCOMM before it can acknowledge the first MDR request.
        if self._stop_event.wait(0.15):
            return False, "RFCOMM disconnected before handshake"

        # The window can fetch nonessential fields incrementally. Keep full
        # discovery for CLI callers that do not run its maintenance timer.
        commands = (
            Xm5V2Protocol.get_protocol_info(),
            Xm5V2Protocol.get_model_name(),
            Xm5V2Protocol.get_firmware_version(),
            Xm5V2Protocol.get_battery(),
            Xm5V2Protocol.get_ambient_sound(),
            Xm5V2Protocol.get_equalizer(),
            Xm5V2Protocol.get_dsee_extreme(),
            Xm5V2Protocol.get_speak_to_chat_enabled(),
            Xm5V2Protocol.get_connection_quality(),
            Xm5V2Protocol.get_multipoint_devices(),
            Xm5V2Protocol.get_audio_codec(),
        )
        if essentials_only:
            commands = (commands[0], QUERIES["ambient"])
        for init_cmd in commands:
            if init_cmd == QUERIES["ambient"]:
                ok, message = self.read_setting("ambient")
            else:
                ok, message = self.send_command(init_cmd)
            if not ok:
                self.disconnect()
                with self._lock:
                    self._state.last_error = message
                return False, message
        return True, f"Connected to {address}"

    def disconnect(self) -> None:
        self._stop_event.set()
        with self._lock:
            sock = self._sock
            self._sock = None
            if sock is not None and self._control_opened_at is not None:
                # Record even a link lost before the first setting was read.
                # A failed dial never opened a control session and is not a loss.
                now = time.monotonic()
                self.last_closed_control = (self._address, now, now - self._control_opened_at)
                self._control_opened_at = None
            dialing, self._dialing = self._dialing, None
            self.generation += 1
            self._reports.clear()
            self.received.clear()
            self._waiting_for = None
            self._ack_event.set()
            self._ambient_reply.set()
            if sock and self.observation:
                self.observation("observation", (now_ms(),self._address,None))
            self._state.connection_state = "DISCONNECTED"
            self._report_changed.notify_all()
        if dialing is not None:
            try:
                dialing.close()
            except OSError:
                pass
        if sock is not None:
            try:
                try:
                    sock.shutdown(socket.SHUT_RDWR)
                except (OSError, AttributeError):
                    pass
                sock.close()
            except OSError as exc:
                self._append_log("ERROR", "RFCOMM", "CLOSE_FAILED", "", str(exc))
        if (
            self._reader_thread is not None
            and self._reader_thread.is_alive()
            and self._reader_thread is not threading.current_thread()
        ):
            self._reader_thread.join(timeout=2.0)

    def reports(self) -> dict[str, bytes]:
        with self._lock:
            return dict(self._reports)

    def read_setting(self, key: str) -> Tuple[bool, str]:
        attempts = 2
        with self._command_lock:
            generation = self.generation
            for attempt in range(attempts):
                with self._report_changed:
                    if generation != self.generation or self._state.connection_state != "CONNECTED":
                        return False, "设置连接已更改"
                    self._waiting_for = key
                ok, message = self.send_command(QUERIES[key])
                with self._report_changed:
                    if ok and key != "ambient":
                        self._report_changed.wait_for(
                            lambda: self._waiting_for is None or self.generation != generation,
                            timeout=1.45,
                        )
                    if self.generation != generation:
                        return False, "连接已更改，未重发设置"
                    received = self._waiting_for is None
                    self._waiting_for = None
                    if ok and received:
                        return True, "已读取耳机状态"
                if attempt + 1 < attempts:
                    time.sleep(.12)
            return False, message if not ok else f"{key} 未收到新的耳机回读"

    def write_setting(self, key: str, command: V2Command) -> Tuple[bool, str]:
        with self._command_lock:
            generation = self.generation
            ok, message = self.send_command(command)
            if not ok:
                return False, message
            if key == "ambient":
                return ok, message
            # A transport ACK means the command arrived. Verify by reading again,
            # without re-sending a write if the first report is still the old value.
            for delay in (0, .5 if key == "devices" else .18):
                if delay:
                    time.sleep(delay)
                if generation != self.generation:
                    return False, "设置连接已更改"
                ok, message = self.read_setting(key)
                if not ok:
                    return False, message
                with self._lock:
                    if generation != self.generation:
                        return False, "设置连接已更改"
                    actual = self._reports.get(key, b"")
                    expected = command.payload[2:]
                    if key == "devices":
                        matches = any(d.is_playing_audio and d.mac_address.upper() == expected.decode("ascii")
                                      for d in self._state.connected_devices)
                    else:
                        if key in ("chat", "power", "volume") or (key == "eq" and len(expected) == 2):
                            expected = expected[:1]
                        matches = actual.startswith(expected)
                if matches:
                    return True, "已由耳机确认"
            return False, "耳机返回了不同的设置，已按实际状态刷新"

    def _send_whitelisted_command(self, command: V2Command) -> Tuple[bool, str]:
        with self._command_lock:
            generation = self.generation
            ok, message = self._exchange(command)
            if not ok or command.data_type != DATA_TYPE_MDR_T1 or command.payload[:2] != bytes.fromhex("68 17"):
                return ok, message
            for attempt in range(2):
                if attempt:
                    time.sleep(.16)
                if generation != self.generation:
                    return False, "设置连接已更改"
                # Both transports wait for a fresh 67 17 inside _exchange.
                ok, message = self._exchange(Xm5V2Protocol.get_ambient_sound())
                if generation != self.generation:
                    return False, "设置连接已更改"
                if not ok:
                    if attempt == 0:
                        continue
                    # A new socket without a single verified state cannot be
                    # used. On an established link, probe again without a SET.
                    if "ambient" not in self.reports():
                        self.disconnect()
                    else:
                        self.received.pop("ambient", None)
                    return False, message
                actual = self.reports().get("ambient")
                if not actual:
                    break
                if actual[1:] == command.payload[3:]:
                    return True, "NC/AMB verified"
            return False, "XM5 returned different NC/AMB settings"

    def _exchange(self, command: V2Command) -> Tuple[bool, str]:
        read_ambient = command.data_type == DATA_TYPE_MDR_T1 and command.payload == bytes.fromhex("66 17")
        if read_ambient:
            self._ambient_reply.clear()
        with self._lock:
            sock = self._sock
            if sock is None or self._state.connection_state != "CONNECTED":
                return False, "RFCOMM socket is not connected"
            seq = self._tx_seq
            self._tx_seq = V2FrameCodec.next_seq(self._tx_seq)
            self._expected_ack_seq = V2FrameCodec.next_seq(seq)
            self._ack_event.clear()

        frame = V2Frame(command.data_type, seq, command.payload)
        wire = V2FrameCodec.encode(frame)
        try:
            with self._wire_lock:
                sock.sendall(wire)
        except OSError as exc:
            self._append_log("ERROR", "RFCOMM", command.name, to_hex_string(wire), f"Send failed: {exc}")
            self.disconnect()
            return False, str(exc)

        self._append_log(
            "TX",
            V2FrameCodec.data_type_label(command.data_type),
            command.name,
            to_hex_string(wire),
            command.summary,
        )
        # Wait briefly for 1-bit SEQ ACK (Stop-and-Wait ARQ)
        acked = self._ack_event.wait(timeout=1.45)
        is_read = (command.data_type, command.payload) in {
            (query.data_type, query.payload) for query in QUERIES.values()
        }
        if not acked and (is_read or command.payload == Xm5V2Protocol.get_protocol_info().payload) and sock is self._sock:
            # The same sequence number allows the receiver to recognize a duplicate GET.
            try:
                with self._wire_lock:
                    sock.sendall(wire)
                acked = self._ack_event.wait(timeout=1.45)
            except OSError:
                acked = False
        if sock is not self._sock:
            return False, "设置连接已更改"
        if not acked:
            message = f"{command.name}: ACK timeout"
        elif read_ambient and not self._ambient_reply.wait(timeout=1.45):
            return False, "NC/AMB readback timeout"
        elif self.get_state().connection_state != "CONNECTED":
            return False, "RFCOMM disconnected"
        else:
            return True, "NC/AMB read back" if read_ambient else "ACK received"
        self._append_log("ERROR", "RFCOMM", command.name, "", message)
        if sock is self._sock:
            self.disconnect()
        return False, message

    def accept_report(self, frame, event):
        with self._report_changed:
            if isinstance(event, MultipointDeviceListEvent):
                previous = next((d.mac_address for d in self._state.connected_devices if d.is_playing_audio), None)
                active = next((d.mac_address for d in event.devices if d.is_playing_audio), None)
                if previous != active:
                    self._state.codec = AudioCodec.UNKNOWN
                    self._reports.pop("codec", None)
                    self.received.pop("codec", None)
            self._apply_parsed_event(event)
            reply = REPLIES.get((frame.data_type, frame.payload[:2]))
            if reply:
                key, queried = reply
                self._reports[key] = frame.payload[2:]
                self.received[key] = time.monotonic()
                if queried and self._waiting_for == key:
                    self._waiting_for = None
                    self._report_changed.notify_all()
        if isinstance(event, AmbientSoundEvent) and frame.payload[:2] == bytes.fromhex("67 17"):
            self._ambient_reply.set()

    def observe_frame(self, frame):
        payload = frame.payload
        playback = frame.data_type == DATA_TYPE_MDR_T1 and payload[:3] == b"\xa5\x01\x00"
        reply = REPLIES.get((frame.data_type,payload[:2]))
        if not playback and (not reply or reply[0] not in ("battery","devices","codec","ambient","eq")):
            return
        with self._lock:
            if self._state.connection_state != "CONNECTED":
                return
            state = self._state
            seen = self._reports
            devices = state.connected_devices if "devices" in seen else []
            slot = next((d.mac_address for d in devices if d.is_playing_audio), None)
            if slot != self._slot:
                self._slot = slot
                self._playing = None
            if playback and len(payload)>=4 and payload[3] in (1,2):
                self._playing = payload[3] == 1
            values = dict(playing=self._playing,
                battery=state.battery_level if "battery" in seen and 0<=state.battery_level<=100 else None,
                charging=state.is_charging if "battery" in seen else None,
                codec=state.codec.value if "codec" in seen else "UNKNOWN",
                mode=state.ambient_sound_mode.value if "ambient" in seen else "UNKNOWN",
                level=state.ambient_sound_level if "ambient" in seen else 0,
                eq=state.eq_preset.value if "eq" in seen else "UNKNOWN",
                multi=sum(d.is_connected for d in devices)>=2)
            self.observation("observation", (now_ms(),self._address,values))

    def _reader_loop(self, sock, decoder) -> None:
        while not self._stop_event.is_set() and sock is self._sock:
            try:
                chunk = sock.recv(1024)
            except socket.timeout:
                continue
            except OSError as exc:
                if not self._stop_event.is_set() and sock is self._sock:
                    self._append_log("ERROR", "RFCOMM", "RX_ERROR", "", str(exc))
                    with self._lock:
                        self._state.connection_state = "DISCONNECTED"
                        self._state.last_error = str(exc)
                    self.disconnect()
                return
            if sock is not self._sock:
                return
            if not chunk:
                self._append_log("INFO", "RFCOMM", "DISCONNECTED", "", "RFCOMM peer closed the connection")
                self.disconnect()
                return

            for res in decoder.feed(chunk):
                if sock is not self._sock:
                    return
                if not isinstance(res, DecodeSuccess):
                    self._append_log("ERROR", "FRAME", "DECODE_ERROR", "", res.reason)
                    continue
                frame = res.frame
                if frame.data_type == DATA_TYPE_ACK:
                    if self._expected_ack_seq is None or (frame.seq_num & 0x01) == self._expected_ack_seq:
                        self._ack_event.set()
                    continue

                # Send mandatory 1-bit SEQ ACK back to headphones
                ack_wire = V2FrameCodec.encode(V2FrameCodec.build_ack(frame.seq_num))
                try:
                    with self._wire_lock:
                        sock.sendall(ack_wire)
                except OSError as exc:
                    self._append_log("ERROR", "RFCOMM", "ACK_FAILED", "", str(exc))
                    self.disconnect()
                    return

                event = Xm5V2Protocol.parse_inbound(frame)
                if event is not None:
                    self.accept_report(frame, event)
                if self.observation:
                    self.observe_frame(frame)
                self._append_log(
                    "RX",
                    V2FrameCodec.data_type_label(frame.data_type),
                    type(event).__name__ if event else "RAW_FRAME",
                    to_hex_string(frame.payload),
                    str(event) if event else f"Unparsed frame ({len(frame.payload)} B)",
                )


# ---------------------------------------------------------------------------
# 3. Unified Companion Controller (Arbitration + LAN WS + Voice + Sessions)
# ---------------------------------------------------------------------------


class CompanionController:
    """High-level Windows Desktop Companion state machine & orchestrator."""

    def __init__(
        self,
        backend: Optional[HeadphoneBackend] = None,
        voice_notifier: Optional[VoiceNotifier] = None,
        demo_mode: bool = True,
        bt_mac: Optional[str] = None,
        bt_channel: Optional[int] = None,
    ) -> None:
        self._lock = threading.RLock()
        self.demo_mode = demo_mode
        self.bt_mac = bt_mac
        self.bt_channel = bt_channel
        self.backend: HeadphoneBackend = backend or (
            DemoHeadphoneBackend(auto_connect=True) if demo_mode else WindowsRfcommBackend()
        )
        self.voice = voice_notifier or VoiceNotifier()
        self._control_holder: ControlHolder = ControlHolder.PC if demo_mode else ControlHolder.PHONE
        self._remote_state: Optional[StateUpdatePayload] = None
        self._notifications: Deque[NotificationLogItem] = deque(maxlen=50)
        self._notif_seq = 0
        self._sessions: List[ListeningSessionRecord] = [
            ListeningSessionRecord(
                start_time_ms=now_ms() - 45 * 60 * 1000,
                end_time_ms=now_ms() - 10 * 60 * 1000,
                duration_minutes=35,
                ambient_mode="NOISE_CANCELING",
                codec="LDAC",
                eq_preset="MANUAL",
                avg_volume_percent=54,
            )
        ] if demo_mode else []
        self._hotkey_manager: Optional[Any] = None

        self.ws_client = LanSyncClient(
            on_state_update=self._on_ws_state_update,
            on_notification=self._on_ws_notification,
            on_control_handoff=self._on_ws_control_handoff,
            on_session_sync=self._on_ws_session_sync,
            on_command=self._on_ws_command,
        )

    @property
    def control_holder(self) -> ControlHolder:
        with self._lock:
            return self._control_holder

    def is_pc_active_audio_device(self) -> bool:
        """Return True if Windows PC is currently the active Multipoint audio source."""
        snap = self.get_dashboard_snapshot()
        devices = snap["headphone"].get("connectedDevices", [])
        if not devices:
            return True
        for dev in devices:
            name = str(dev.get("name", "")).lower()
            if dev.get("isPlayingAudio") and any(k in name for k in ("win", "pc", "desktop", "laptop", "computer")):
                return True
        # If none explicitly matched a phone name while playing, default to PC active when control holder is PC
        for dev in devices:
            if dev.get("isPlayingAudio"):
                return False
        return True

    def connect_ws(self, url: str) -> None:
        self.ws_client.connect(url)

    def disconnect_ws(self) -> None:
        self.ws_client.disconnect()

    def request_control_handoff(self, target: ControlHolder, reason: str = "desktop_dashboard") -> Tuple[bool, str]:
        """Arbitrate RFCOMM control ownership between PHONE and PC."""
        with self._lock:
            ws_up = self.ws_client.is_connected

        if target == ControlHolder.PC:
            if ws_up:
                self.ws_client.send_control_handoff(ControlHolder.PC, action="request", reason=reason)
            ok, msg = self.backend.connect(self.bt_mac, self.bt_channel) if self.backend.get_state().connection_state != "CONNECTED" else (True, "Already connected")
            if not ok:
                return False, msg
            with self._lock:
                self._control_holder = ControlHolder.PC
            if ws_up:
                self.ws_client.send_state_update(self.backend.get_state().to_sync_payload(ControlHolder.PC))
            return ok, f"控制权已切换至电脑端 ({msg})"

        # Handing control back to PHONE
        self.backend.disconnect()
        with self._lock:
            self._control_holder = ControlHolder.PHONE
        if ws_up:
            self.ws_client.send_control_handoff(ControlHolder.PHONE, action="release", reason=reason)
            return True, "已释放电脑 RFCOMM 并交还手机控制权"
        return True, "已释放电脑控制权（未连接手机 WebSocket）"

    def _route_command(self, action: str, params: dict, local_fn) -> Tuple[bool, str]:
        """If PHONE holds control and WS is connected, forward command to Android; else execute locally."""
        with self._lock:
            holder = self._control_holder
            ws_up = self.ws_client.is_connected

        if holder == ControlHolder.PHONE and ws_up:
            sent = self.ws_client.send_command(action, params)
            return sent, ("已通过局域网 WebSocket 下发至手机" if sent else "WebSocket 发送失败")

        ok, msg = local_fn()
        if ok and ws_up and holder == ControlHolder.PC:
            self.ws_client.send_state_update(self.backend.get_state().to_sync_payload(ControlHolder.PC))
        return ok, msg

    def set_ambient_sound(self, mode: AmbientSoundMode, level: int, focus_on_voice: bool) -> Tuple[bool, str]:
        return self._route_command(
            "set_ambient_sound",
            {"mode": mode.value, "level": int(level), "focusOnVoice": bool(focus_on_voice)},
            lambda: self.backend.set_ambient_sound(mode, level, focus_on_voice),
        )

    def set_eq_preset(self, preset: EqPreset) -> Tuple[bool, str]:
        return self._route_command(
            "set_eq_preset",
            {"preset": preset.value},
            lambda: self.backend.set_eq_preset(preset),
        )

    def set_custom_eq(self, bands: Sequence[int], clear_bass: int) -> Tuple[bool, str]:
        return self._route_command(
            "set_custom_eq",
            {"bands": [int(b) for b in bands][:5], "clearBass": int(clear_bass)},
            lambda: self.backend.set_custom_eq(bands, clear_bass),
        )

    def set_dsee_extreme(self, enabled: bool) -> Tuple[bool, str]:
        return self._route_command(
            "set_dsee",
            {"enabled": bool(enabled)},
            lambda: self.backend.set_dsee_extreme(enabled),
        )

    def set_speak_to_chat(
        self,
        enabled: bool,
        sensitivity: SpeakToChatSensitivity = SpeakToChatSensitivity.AUTO,
        duration: SpeakToChatDuration = SpeakToChatDuration.STANDARD_15S,
    ) -> Tuple[bool, str]:
        return self._route_command(
            "set_speak_to_chat",
            {
                "enabled": bool(enabled),
                "sensitivity": sensitivity.value,
                "duration": duration.value,
            },
            lambda: self.backend.set_speak_to_chat(enabled, sensitivity, duration),
        )

    def set_connection_quality(self, mode: ConnectionQualityMode) -> Tuple[bool, str]:
        return self._route_command(
            "set_connection_quality",
            {"mode": mode.value},
            lambda: self.backend.set_connection_quality(mode),
        )

    def switch_active_audio_device(self, mac_address: str) -> Tuple[bool, str]:
        return self._route_command(
            "switch_audio_device",
            {"macAddress": mac_address},
            lambda: self.backend.switch_active_audio_device(mac_address),
        )

    def power_off(self) -> Tuple[bool, str]:
        return self._route_command("power_off", {}, lambda: self.backend.power_off())

    def test_whitelist_block(self) -> List[Dict[str, Any]]:
        """Attempt blocked dangerous frames (OTA, Factory Reset, Reboot) to verify safety."""
        probes = [
            ("OTA_UPDATE_PROBE", DATA_TYPE_MDR_T1, b"\x32\x00\x01"),
            ("FACTORY_RESET_PROBE", DATA_TYPE_MDR_T1, b"\xF8\x09\x00"),
            ("REBOOT_PROBE", DATA_TYPE_MDR_T1, b"\x98\x00\x16\x01"),
        ]
        results = []
        for label, dt, raw in probes:
            ok, reason = self.backend.send_raw_checked(dt, raw, name=label)
            results.append({"probe": label, "allowed": ok, "reason": reason})
        return results

    def handle_notification(self, app: str, sender: str, text: str, speak: bool = True, force_speak: bool = False) -> NotificationLogItem:
        pc_active = self.is_pc_active_audio_device()
        spoken = False
        if speak:
            spoken = self.voice.announce(app, sender, text, pc_is_active_audio=pc_active, force=force_speak)
        with self._lock:
            self._notif_seq += 1
            item = NotificationLogItem(
                id=self._notif_seq,
                timestamp_ms=now_ms(),
                app=app,
                sender=sender,
                text=text,
                spoken=spoken,
            )
            self._notifications.appendleft(item)
            return item

    # --- Incoming LAN WebSocket Handlers ---

    def _on_ws_state_update(self, payload: StateUpdatePayload, _env: SyncEnvelope) -> None:
        with self._lock:
            self._remote_state = payload
            self._control_holder = payload.control_holder

    def _on_ws_notification(self, payload: NotificationPayload, _env: SyncEnvelope) -> None:
        self.handle_notification(payload.app, payload.sender, payload.text, speak=payload.speak)

    def _on_ws_control_handoff(self, payload: ControlHandoffPayload, _env: SyncEnvelope) -> None:
        if payload.target == ControlHolder.PC:
            if self.backend.get_state().connection_state != "CONNECTED":
                ok, _ = self.backend.connect(self.bt_mac, self.bt_channel)
                if not ok:
                    return
            with self._lock:
                self._control_holder = ControlHolder.PC
            self.ws_client.send_control_handoff(ControlHolder.PC, action="ack", reason="pc_accepted")
        else:
            self.backend.disconnect()
            with self._lock:
                self._control_holder = ControlHolder.PHONE
            self.ws_client.send_control_handoff(ControlHolder.PHONE, action="ack", reason="pc_released")

    def _on_ws_session_sync(self, payload: SessionSyncPayload, _env: SyncEnvelope) -> None:
        with self._lock:
            existing_starts = {s.start_time_ms for s in self._sessions}
            for rec in payload.sessions:
                if rec.start_time_ms not in existing_starts:
                    self._sessions.append(rec)
                    existing_starts.add(rec.start_time_ms)
            self._sessions.sort(key=lambda r: r.start_time_ms, reverse=True)

    def _on_ws_command(self, payload: Any, _env: SyncEnvelope) -> None:
        # If PC holds RFCOMM and phone sends a command over WS, execute locally via whitelisted backend
        action = payload.action
        params = payload.params
        if action == "set_ambient_sound":
            self.backend.set_ambient_sound(
                AmbientSoundMode(params.get("mode", "NOISE_CANCELING")),
                int(params.get("level", 12)),
                bool(params.get("focusOnVoice", False)),
            )
        elif action == "set_eq_preset":
            self.backend.set_eq_preset(EqPreset(params.get("preset", "OFF")))
        elif action == "set_custom_eq":
            self.backend.set_custom_eq(params.get("bands", [0, 0, 0, 0, 0]), int(params.get("clearBass", 0)))
        elif action == "set_dsee":
            self.backend.set_dsee_extreme(bool(params.get("enabled", True)))
        elif action == "set_speak_to_chat":
            self.backend.set_speak_to_chat(bool(params.get("enabled", False)))
        elif action == "set_connection_quality":
            self.backend.set_connection_quality(ConnectionQualityMode(params.get("mode", "SOUND_QUALITY")))
        elif action == "power_off":
            self.backend.power_off()
        elif action == "request_state":
            self.ws_client.send_state_update(self.backend.get_state().to_sync_payload(self.control_holder))

    def attach_hotkey_manager(self, manager: Any) -> None:
        with self._lock:
            self._hotkey_manager = manager

    def get_dashboard_snapshot(self) -> Dict[str, Any]:
        with self._lock:
            ws_status = self.ws_client.status
            holder = self._control_holder
            remote = self._remote_state
            notifs = [n.to_dict() for n in self._notifications]
            sessions = [s.to_dict() for s in self._sessions]
            hk_mgr = self._hotkey_manager

        local_state = self.backend.get_state()
        if holder == ControlHolder.PHONE and ws_status.connected and remote is not None:
            hp_dict = remote.to_dict()
            hp_dict["backendMode"] = "PHONE_WS_RELAY"
            hp_dict["lastError"] = ws_status.last_error
        else:
            hp_dict = local_state.to_dict()

        hotkeys_status = (
            hk_mgr.status_dict()
            if hk_mgr is not None
            else {
                "enabled": False,
                "active": False,
                "supported": True,
                "registeredCount": 0,
                "totalBindings": 4,
                "failedSpecs": [],
                "triggerCount": 0,
                "lastTriggered": "",
                "lastError": "",
                "bindings": [
                    {"id": 1, "spec": "Ctrl+Alt+N", "action": "nc", "label": "降噪 (Noise Canceling)", "registered": False},
                    {"id": 2, "spec": "Ctrl+Alt+A", "action": "amb", "label": "环境声音 (Ambient Sound)", "registered": False},
                    {"id": 3, "spec": "Ctrl+Alt+O", "action": "off", "label": "关闭环境声音控制 (Off)", "registered": False},
                    {"id": 4, "spec": "Ctrl+Alt+H", "action": "handoff", "label": "接管 / 交还控制权 (PC ↔ 手机)", "registered": False},
                ],
            }
        )

        return {
            "headphone": hp_dict,
            "controlHolder": holder.value,
            "wsSync": ws_status.to_dict(),
            "voiceNotify": {
                **self.voice.config.to_dict(),
                "spokenCount": self.voice.spoken_count,
                "lastSpoken": self.voice.last_spoken,
            },
            "hotkeys": hotkeys_status,
            "notifications": notifs,
            "sessions": sessions,
            "protocolLogs": [e.to_dict() for e in self.backend.get_logs()[:60]],
            "bluetoothSupported": WindowsRfcommBackend.is_supported(),
        }

    def shutdown(self) -> None:
        if self._hotkey_manager is not None:
            try:
                self._hotkey_manager.stop()
            except Exception:
                pass
        self.ws_client.disconnect()
        self.backend.disconnect()
        self.voice.stop()
