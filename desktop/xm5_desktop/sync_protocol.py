"""LAN WebSocket JSON sync protocol shared between Android & Windows XM5 Connect.

Standard JSON envelope (port 18556):
    {
      "type": "state_update" | "command" | "notification" | "control_handoff" | "session_sync",
      "timestampMs": 1730000000000,
      "payload": { ... }
    }
"""

from __future__ import annotations

import json
import time
from dataclasses import dataclass, field
from enum import Enum
from typing import Any, Dict, List, Optional, Tuple


DEFAULT_WS_PORT = 18556


class SyncMessageType(str, Enum):
    STATE_UPDATE = "state_update"
    COMMAND = "command"
    NOTIFICATION = "notification"
    CONTROL_HANDOFF = "control_handoff"
    SESSION_SYNC = "session_sync"


class ControlHolder(str, Enum):
    PHONE = "PHONE"
    PC = "PC"


def now_ms() -> int:
    return int(time.time() * 1000)


@dataclass
class SyncEnvelope:
    msg_type: SyncMessageType
    payload: Dict[str, Any]
    timestamp_ms: int = field(default_factory=now_ms)

    def to_dict(self) -> Dict[str, Any]:
        return {
            "type": self.msg_type.value,
            "timestampMs": self.timestamp_ms,
            "payload": self.payload,
        }

    def to_json(self) -> str:
        return json.dumps(self.to_dict(), ensure_ascii=False, separators=(",", ":"))

    @classmethod
    def from_json(cls, raw: str) -> "SyncEnvelope":
        obj = json.loads(raw)
        if not isinstance(obj, dict):
            raise ValueError("Sync envelope must be a JSON object")
        raw_type = obj.get("type")
        if not isinstance(raw_type, str):
            raise ValueError("Missing string field 'type'")
        try:
            msg_type = SyncMessageType(raw_type)
        except ValueError as exc:
            raise ValueError(f"Unsupported sync message type: {raw_type}") from exc

        ts = obj.get("timestampMs", obj.get("timestamp_ms", now_ms()))
        payload = obj.get("payload", {})
        if not isinstance(payload, dict):
            raise ValueError("Field 'payload' must be a JSON object")
        return cls(msg_type=msg_type, payload=payload, timestamp_ms=int(ts))


# ---------------------------------------------------------------------------
# Typed Payloads for the 5 LAN Sync Message Types
# ---------------------------------------------------------------------------


@dataclass
class StateUpdatePayload:
    device_name: str = "WH-1000XM5"
    firmware_version: str = "2.5.1"
    connection_state: str = "CONNECTED"
    battery_level: int = 86
    is_charging: bool = False
    codec: str = "LDAC"
    ambient_sound_mode: str = "NOISE_CANCELING"
    ambient_sound_level: int = 12
    focus_on_voice: bool = False
    eq_preset: str = "MANUAL"
    eq_bands: List[int] = field(default_factory=lambda: [1, 2, 1, 2, 3])
    clear_bass: int = 2
    dsee_extreme: bool = True
    speak_to_chat_enabled: bool = False
    speak_to_chat_sensitivity: str = "AUTO"
    speak_to_chat_duration: str = "STANDARD_15S"
    connection_quality_mode: str = "SOUND_QUALITY"
    multipoint_enabled: bool = True
    control_holder: ControlHolder = ControlHolder.PHONE
    connected_devices: List[Dict[str, Any]] = field(default_factory=list)

    def to_dict(self) -> Dict[str, Any]:
        return {
            "deviceName": self.device_name,
            "firmwareVersion": self.firmware_version,
            "connectionState": self.connection_state,
            "batteryLevel": self.battery_level,
            "isCharging": self.is_charging,
            "codec": self.codec,
            "ambientSoundMode": self.ambient_sound_mode,
            "ambientSoundLevel": self.ambient_sound_level,
            "focusOnVoice": self.focus_on_voice,
            "eqPreset": self.eq_preset,
            "eqBands": list(self.eq_bands),
            "clearBass": self.clear_bass,
            "dseeExtreme": self.dsee_extreme,
            "speakToChatEnabled": self.speak_to_chat_enabled,
            "speakToChatSensitivity": self.speak_to_chat_sensitivity,
            "speakToChatDuration": self.speak_to_chat_duration,
            "connectionQualityMode": self.connection_quality_mode,
            "multipointEnabled": self.multipoint_enabled,
            "controlHolder": self.control_holder.value,
            "connectedDevices": list(self.connected_devices),
        }

    @classmethod
    def from_dict(cls, data: Dict[str, Any]) -> "StateUpdatePayload":
        holder_raw = str(data.get("controlHolder", "PHONE")).upper()
        holder = ControlHolder.PC if holder_raw == "PC" else ControlHolder.PHONE
        bands_raw = data.get("eqBands", [0, 0, 0, 0, 0])
        bands = [int(x) for x in bands_raw][:5] if isinstance(bands_raw, list) else [0, 0, 0, 0, 0]
        while len(bands) < 5:
            bands.append(0)
        devices_raw = data.get("connectedDevices", [])
        devices = list(devices_raw) if isinstance(devices_raw, list) else []
        return cls(
            device_name=str(data.get("deviceName", "WH-1000XM5")),
            firmware_version=str(data.get("firmwareVersion", "2.5.1")),
            connection_state=str(data.get("connectionState", "CONNECTED")),
            battery_level=int(data.get("batteryLevel", 0)),
            is_charging=bool(data.get("isCharging", False)),
            codec=str(data.get("codec", "UNKNOWN")),
            ambient_sound_mode=str(data.get("ambientSoundMode", "NOISE_CANCELING")),
            ambient_sound_level=int(data.get("ambientSoundLevel", 12)),
            focus_on_voice=bool(data.get("focusOnVoice", False)),
            eq_preset=str(data.get("eqPreset", "OFF")),
            eq_bands=bands,
            clear_bass=int(data.get("clearBass", 0)),
            dsee_extreme=bool(data.get("dseeExtreme", False)),
            speak_to_chat_enabled=bool(data.get("speakToChatEnabled", False)),
            speak_to_chat_sensitivity=str(data.get("speakToChatSensitivity", "AUTO")),
            speak_to_chat_duration=str(data.get("speakToChatDuration", "STANDARD_15S")),
            connection_quality_mode=str(data.get("connectionQualityMode", "SOUND_QUALITY")),
            multipoint_enabled=bool(data.get("multipointEnabled", True)),
            control_holder=holder,
            connected_devices=devices,
        )


@dataclass
class CommandPayload:
    action: str
    params: Dict[str, Any] = field(default_factory=dict)

    def to_dict(self) -> Dict[str, Any]:
        # Include params both nested and mirrored cleanly via 'params' per agreed schema
        return {
            "action": self.action,
            "params": dict(self.params),
        }

    @classmethod
    def from_dict(cls, data: Dict[str, Any]) -> "CommandPayload":
        action = str(data.get("action", "")).strip()
        if not action:
            raise ValueError("Command payload missing 'action'")
        if isinstance(data.get("params"), dict):
            params = dict(data["params"])
        else:
            params = {k: v for k, v in data.items() if k != "action"}
        return cls(action=action, params=params)


@dataclass
class NotificationPayload:
    app: str
    sender: str
    text: str
    speak: bool = True

    def to_dict(self) -> Dict[str, Any]:
        return {
            "app": self.app,
            "sender": self.sender,
            "text": self.text,
            "speak": self.speak,
        }

    @classmethod
    def from_dict(cls, data: Dict[str, Any]) -> "NotificationPayload":
        return cls(
            app=str(data.get("app", "手机通知")),
            sender=str(data.get("sender", "")),
            text=str(data.get("text", "")),
            speak=bool(data.get("speak", True)),
        )


@dataclass
class ControlHandoffPayload:
    target: ControlHolder
    action: str = "request"  # "request" | "release" | "ack" | "grant"
    reason: str = ""

    def to_dict(self) -> Dict[str, Any]:
        return {
            "target": self.target.value,
            "action": self.action,
            "reason": self.reason,
        }

    @classmethod
    def from_dict(cls, data: Dict[str, Any]) -> "ControlHandoffPayload":
        target_raw = str(data.get("target", "PHONE")).upper()
        target = ControlHolder.PC if target_raw == "PC" else ControlHolder.PHONE
        return cls(
            target=target,
            action=str(data.get("action", "request")),
            reason=str(data.get("reason", "")),
        )


@dataclass
class ListeningSessionRecord:
    start_time_ms: int
    end_time_ms: int
    duration_minutes: int
    ambient_mode: str = "NOISE_CANCELING"
    codec: str = "LDAC"
    eq_preset: str = "MANUAL"
    avg_volume_percent: int = 55

    def to_dict(self) -> Dict[str, Any]:
        return {
            "startTimeMs": self.start_time_ms,
            "endTimeMs": self.end_time_ms,
            "durationMinutes": self.duration_minutes,
            "ambientMode": self.ambient_mode,
            "codec": self.codec,
            "eqPreset": self.eq_preset,
            "avgVolumePercent": self.avg_volume_percent,
        }

    @classmethod
    def from_dict(cls, data: Dict[str, Any]) -> "ListeningSessionRecord":
        return cls(
            start_time_ms=int(data.get("startTimeMs", 0)),
            end_time_ms=int(data.get("endTimeMs", 0)),
            duration_minutes=int(data.get("durationMinutes", 0)),
            ambient_mode=str(data.get("ambientMode", "NOISE_CANCELING")),
            codec=str(data.get("codec", "LDAC")),
            eq_preset=str(data.get("eqPreset", "MANUAL")),
            avg_volume_percent=int(data.get("avgVolumePercent", 50)),
        )


@dataclass
class SessionSyncPayload:
    device: str = "PC"
    sessions: List[ListeningSessionRecord] = field(default_factory=list)

    def to_dict(self) -> Dict[str, Any]:
        return {
            "device": self.device,
            "sessions": [s.to_dict() for s in self.sessions],
        }

    @classmethod
    def from_dict(cls, data: Dict[str, Any]) -> "SessionSyncPayload":
        raw_sessions = data.get("sessions", [])
        sessions = [
            ListeningSessionRecord.from_dict(item)
            for item in raw_sessions
            if isinstance(item, dict)
        ]
        return cls(device=str(data.get("device", "PHONE")), sessions=sessions)


# ---------------------------------------------------------------------------
# High-Level Message Builders & Dispatcher
# ---------------------------------------------------------------------------


def build_state_update(payload: StateUpdatePayload, timestamp_ms: Optional[int] = None) -> str:
    return SyncEnvelope(
        SyncMessageType.STATE_UPDATE,
        payload.to_dict(),
        timestamp_ms=timestamp_ms if timestamp_ms is not None else now_ms(),
    ).to_json()


def build_command(action: str, params: Optional[Dict[str, Any]] = None, timestamp_ms: Optional[int] = None) -> str:
    return SyncEnvelope(
        SyncMessageType.COMMAND,
        CommandPayload(action=action, params=params or {}).to_dict(),
        timestamp_ms=timestamp_ms if timestamp_ms is not None else now_ms(),
    ).to_json()


def build_notification(
    app: str,
    sender: str,
    text: str,
    speak: bool = True,
    timestamp_ms: Optional[int] = None,
) -> str:
    return SyncEnvelope(
        SyncMessageType.NOTIFICATION,
        NotificationPayload(app=app, sender=sender, text=text, speak=speak).to_dict(),
        timestamp_ms=timestamp_ms if timestamp_ms is not None else now_ms(),
    ).to_json()


def build_control_handoff(
    target: ControlHolder,
    action: str = "request",
    reason: str = "",
    timestamp_ms: Optional[int] = None,
) -> str:
    return SyncEnvelope(
        SyncMessageType.CONTROL_HANDOFF,
        ControlHandoffPayload(target=target, action=action, reason=reason).to_dict(),
        timestamp_ms=timestamp_ms if timestamp_ms is not None else now_ms(),
    ).to_json()


def build_session_sync(
    sessions: List[ListeningSessionRecord],
    device: str = "PC",
    timestamp_ms: Optional[int] = None,
) -> str:
    return SyncEnvelope(
        SyncMessageType.SESSION_SYNC,
        SessionSyncPayload(device=device, sessions=sessions).to_dict(),
        timestamp_ms=timestamp_ms if timestamp_ms is not None else now_ms(),
    ).to_json()


ParsedSyncMessage = Tuple[SyncEnvelope, Any]


def decode_sync_message(raw: str) -> ParsedSyncMessage:
    """Parse a raw JSON string into (SyncEnvelope, typed payload dataclass)."""
    env = SyncEnvelope.from_json(raw)
    if env.msg_type == SyncMessageType.STATE_UPDATE:
        return env, StateUpdatePayload.from_dict(env.payload)
    if env.msg_type == SyncMessageType.COMMAND:
        return env, CommandPayload.from_dict(env.payload)
    if env.msg_type == SyncMessageType.NOTIFICATION:
        return env, NotificationPayload.from_dict(env.payload)
    if env.msg_type == SyncMessageType.CONTROL_HANDOFF:
        return env, ControlHandoffPayload.from_dict(env.payload)
    if env.msg_type == SyncMessageType.SESSION_SYNC:
        return env, SessionSyncPayload.from_dict(env.payload)
    raise ValueError(f"Unhandled message type: {env.msg_type}")
