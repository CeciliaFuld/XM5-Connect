"""Sony WH-1000XM5 MDR V2 protocol codec, strict CommandWhitelist, and builders/parsers.

Matches the Android implementation (`V2FrameCodec.kt`, `CommandWhitelist.kt`,
`Xm5V2Protocol.kt`) 1:1 in wire framing, escaping, checksums, 1-bit SEQ ACK,
whitelist safety blocking, and payload byte layouts.
"""

from __future__ import annotations

from dataclasses import dataclass, field
from enum import Enum
from typing import List, Optional, Sequence, Tuple, Union

# ---------------------------------------------------------------------------
# Sony MDR V2 Framing & Transport Constants
# ---------------------------------------------------------------------------

SONY_V2_SERVICE_UUID = "956c7b26-d49a-4ba8-b03f-b17d393cb6e2"
SONY_V2_UUID_PREFIX = "956c7b26-"

START_MARKER = 0x3E
END_MARKER = 0x3C
ESCAPE_MARKER = 0x3D
ESCAPE_XOR_MASK = 0x10

DATA_TYPE_ACK = 0x01
DATA_TYPE_MDR_T1 = 0x0C  # Table 1 (DATA_MDR)
DATA_TYPE_MDR_T2 = 0x0E  # Table 2 (DATA_MDR_NO2)

MIN_UNESCAPED_LENGTH = 7  # dataType(1) + seq(1) + len(4) + checksum(1)
MAX_FRAME_BUFFER_BYTES = 16 * 1024

NCASM_INQUIRED_TYPE_XM5 = 0x17
NCASM_INQUIRED_TYPE_FALLBACK = 0x15

DEFAULT_SLOT_TOUCH_PANEL = 0xD1
DEFAULT_SLOT_MULTIPOINT = 0xD2

ALERT_MULTIPOINT_LDAC_DISABLE = 0x06
ALERT_MULTIPOINT_DISCONNECT = 0x07


def to_hex_byte(value: int) -> str:
    return f"{value & 0xFF:02X}"


def to_hex_string(data: bytes | bytearray) -> str:
    return " ".join(f"{b:02X}" for b in data)


# ---------------------------------------------------------------------------
# Domain Enums (matching Android HeadphoneModels.kt)
# ---------------------------------------------------------------------------


class AmbientSoundMode(str, Enum):
    NOISE_CANCELING = "NOISE_CANCELING"
    AMBIENT_SOUND = "AMBIENT_SOUND"
    OFF = "OFF"


class AudioCodec(str, Enum):
    LDAC = "LDAC"
    AAC = "AAC"
    SBC = "SBC"
    UNKNOWN = "UNKNOWN"


class ConnectionQualityMode(str, Enum):
    SOUND_QUALITY = "SOUND_QUALITY"
    STABLE_CONNECTION = "STABLE_CONNECTION"


class SpeakToChatSensitivity(str, Enum):
    AUTO = "AUTO"
    HIGH = "HIGH"
    LOW = "LOW"


class SpeakToChatDuration(str, Enum):
    SHORT_5S = "SHORT_5S"
    STANDARD_15S = "STANDARD_15S"
    LONG_30S = "LONG_30S"
    MANUAL = "MANUAL"


class AutoPowerOffMode(str, Enum):
    OFF_WHEN_REMOVED = "OFF_WHEN_REMOVED"
    UNKNOWN = "UNKNOWN"
    DO_NOT_TURN_OFF = "DO_NOT_TURN_OFF"


class NcAmbButtonFunction(str, Enum):
    NC_AMB_OFF = "NC_AMB_OFF"
    NC_AMB = "NC_AMB"
    AMB_OFF = "AMB_OFF"
    NC_OFF = "NC_OFF"


class VoiceAssistantMode(str, Enum):
    SYSTEM_DEFAULT = "SYSTEM_DEFAULT"
    GOOGLE_ASSISTANT = "GOOGLE_ASSISTANT"
    ALEXA = "ALEXA"
    XIAOWEI = "XIAOWEI"
    UNKNOWN = "UNKNOWN"
    OFF = "OFF"


class QuickAccessSlot(str, Enum):
    NONE = "NONE"
    SPOTIFY_TAP = "SPOTIFY_TAP"
    ENDEL = "ENDEL"
    QQ_MUSIC = "QQ_MUSIC"
    UNKNOWN = "UNKNOWN"


class EqPreset(str, Enum):
    OFF = "OFF"
    BRIGHT = "BRIGHT"
    EXCITED = "EXCITED"
    MELLOW = "MELLOW"
    RELAXED = "RELAXED"
    VOCAL = "VOCAL"
    TREBLE_BOOST = "TREBLE_BOOST"
    BASS_BOOST = "BASS_BOOST"
    SPEECH = "SPEECH"
    MANUAL = "MANUAL"
    CUSTOM_1 = "CUSTOM_1"
    CUSTOM_2 = "CUSTOM_2"

    @property
    def default_bands(self) -> List[int]:
        return list(_EQ_PRESET_DEFAULTS[self][0])

    @property
    def default_clear_bass(self) -> int:
        return _EQ_PRESET_DEFAULTS[self][1]


_EQ_PRESET_DEFAULTS = {
    EqPreset.OFF: ([0, 0, 0, 0, 0], 0),
    EqPreset.BRIGHT: ([0, 2, 4, 5, 4], 0),
    EqPreset.EXCITED: ([3, 1, 0, 3, 4], 4),
    EqPreset.MELLOW: ([-2, 0, 1, -1, -2], 1),
    EqPreset.RELAXED: ([-1, -1, 0, -2, -3], 0),
    EqPreset.VOCAL: ([-2, 1, 4, 2, -1], 0),
    EqPreset.TREBLE_BOOST: ([-1, 0, 2, 5, 6], 0),
    EqPreset.BASS_BOOST: ([4, 2, 0, 0, 0], 6),
    EqPreset.SPEECH: ([-3, 2, 5, 3, -2], -2),
    EqPreset.MANUAL: ([1, 2, 1, 2, 3], 2),
    EqPreset.CUSTOM_1: ([2, 1, 0, 2, 3], 3),
    EqPreset.CUSTOM_2: ([-1, 1, 3, 2, 1], 1),
}


# ---------------------------------------------------------------------------
# V2 Frame & Codec (0x3E ... 0x3C, 0x3D XOR 0x10 escaping, 4B BE len, sum%256)
# ---------------------------------------------------------------------------


@dataclass(frozen=True)
class V2Frame:
    data_type: int
    seq_num: int
    payload: bytes

    def __str__(self) -> str:
        return (
            f"V2Frame(type={V2FrameCodec.data_type_label(self.data_type)}, "
            f"seq={self.seq_num & 0xFF}, payload={to_hex_string(self.payload)})"
        )


@dataclass(frozen=True)
class V2Command:
    data_type: int
    payload: bytes
    name: str
    summary: str


@dataclass(frozen=True)
class DecodeSuccess:
    frame: V2Frame


@dataclass(frozen=True)
class DecodeError:
    reason: str


DecodeResult = Union[DecodeSuccess, DecodeError]


class V2FrameCodec:
    """Sony MDR V2 RFCOMM framing codec."""

    START_MARKER = START_MARKER
    END_MARKER = END_MARKER
    ESCAPE_MARKER = ESCAPE_MARKER
    DATA_TYPE_ACK = DATA_TYPE_ACK
    DATA_TYPE_MDR_T1 = DATA_TYPE_MDR_T1
    DATA_TYPE_MDR_T2 = DATA_TYPE_MDR_T2

    @staticmethod
    def next_seq(seq: int) -> int:
        """Toggle 1-bit Sony RFCOMM ARQ sequence number (0 <-> 1)."""
        return 1 - (seq & 0x01)

    @staticmethod
    def build_ack(received_seq: int) -> V2Frame:
        """Build an ACK frame with seq = 1 - received_seq and empty payload."""
        return V2Frame(
            data_type=DATA_TYPE_ACK,
            seq_num=V2FrameCodec.next_seq(received_seq),
            payload=b"",
        )

    @staticmethod
    def compute_checksum(data: bytes | bytearray) -> int:
        return sum(data) & 0xFF

    @staticmethod
    def encode(frame: V2Frame) -> bytes:
        payload = bytes(frame.payload)
        length = len(payload)
        header = bytes([
            frame.data_type & 0xFF,
            frame.seq_num & 0x01,
            (length >> 24) & 0xFF,
            (length >> 16) & 0xFF,
            (length >> 8) & 0xFF,
            length & 0xFF,
        ])
        body_no_chk = header + payload
        checksum = V2FrameCodec.compute_checksum(body_no_chk)
        unescaped = body_no_chk + bytes([checksum])

        out = bytearray()
        out.append(START_MARKER)
        for b in unescaped:
            if b in (END_MARKER, ESCAPE_MARKER, START_MARKER):
                out.append(ESCAPE_MARKER)
                out.append(b ^ ESCAPE_XOR_MASK)
            else:
                out.append(b)
        out.append(END_MARKER)
        return bytes(out)

    @staticmethod
    def decode_single(wire_frame: bytes | bytearray) -> DecodeResult:
        if len(wire_frame) < 2 or wire_frame[0] != START_MARKER or wire_frame[-1] != END_MARKER:
            return DecodeError("Missing 0x3E start or 0x3C end marker")
        return V2FrameCodec.decode_escaped_body(wire_frame[1:-1])

    @staticmethod
    def decode_escaped_body(escaped_body: bytes | bytearray) -> DecodeResult:
        unescaped = bytearray()
        i = 0
        n = len(escaped_body)
        while i < n:
            b = escaped_body[i]
            if b == ESCAPE_MARKER:
                if i + 1 >= n:
                    return DecodeError("Truncated escape sequence at end of frame")
                nxt = escaped_body[i + 1]
                if nxt not in (0x2C, 0x2D, 0x2E):
                    return DecodeError(f"Invalid escaped byte 0x{nxt:02X} after 0x3D")
                unescaped.append(nxt ^ ESCAPE_XOR_MASK)
                i += 2
            else:
                unescaped.append(b)
                i += 1

        if len(unescaped) < MIN_UNESCAPED_LENGTH:
            return DecodeError(f"Unescaped frame too short: {len(unescaped)} bytes")

        data_type = unescaped[0]
        seq_num = unescaped[1]
        declared_len = (
            (unescaped[2] << 24)
            | (unescaped[3] << 16)
            | (unescaped[4] << 8)
            | unescaped[5]
        )
        actual_len = len(unescaped) - MIN_UNESCAPED_LENGTH
        if declared_len != actual_len:
            return DecodeError(
                f"Payload length mismatch: header={declared_len}, actual={actual_len}"
            )

        expected_chk = V2FrameCodec.compute_checksum(unescaped[:-1])
        actual_chk = unescaped[-1]
        if expected_chk != actual_chk:
            return DecodeError(
                f"Checksum mismatch: expected=0x{expected_chk:02X}, actual=0x{actual_chk:02X}"
            )

        payload = bytes(unescaped[6 : 6 + declared_len])
        return DecodeSuccess(V2Frame(data_type=data_type, seq_num=seq_num, payload=payload))

    @staticmethod
    def data_type_label(data_type: int) -> str:
        if data_type == DATA_TYPE_ACK:
            return "ACK(0x01)"
        if data_type == DATA_TYPE_MDR_T1:
            return "MDR_T1(0x0C)"
        if data_type == DATA_TYPE_MDR_T2:
            return "MDR_T2(0x0E)"
        return f"TYPE(0x{data_type & 0xFF:02X})"

    class StreamDecoder:
        """Incremental stream decoder for RFCOMM socket reads."""

        def __init__(self) -> None:
            self._buf = bytearray()
            self._in_frame = False

        def reset(self) -> None:
            self._buf.clear()
            self._in_frame = False

        def feed(self, chunk: bytes | bytearray) -> List[DecodeResult]:
            results: List[DecodeResult] = []
            for b in chunk:
                if b == START_MARKER:
                    self._buf.clear()
                    self._in_frame = True
                elif b == END_MARKER and self._in_frame:
                    raw = bytes(self._buf)
                    self._buf.clear()
                    self._in_frame = False
                    results.append(V2FrameCodec.decode_escaped_body(raw))
                elif self._in_frame:
                    if len(self._buf) >= MAX_FRAME_BUFFER_BYTES:
                        self._buf.clear()
                        self._in_frame = False
                        results.append(
                            DecodeError(
                                f"Frame exceeded maximum buffer size ({MAX_FRAME_BUFFER_BYTES} B)"
                            )
                        )
                    else:
                        self._buf.append(b)
            return results


# ---------------------------------------------------------------------------
# Strict Outbound CommandWhitelist (matches Android CommandWhitelist.kt 1:1)
# ---------------------------------------------------------------------------


@dataclass(frozen=True)
class WhitelistAllowed:
    command_name: str
    allowed: bool = True


@dataclass(frozen=True)
class WhitelistBlocked:
    command_name: str
    reason: str
    allowed: bool = False


WhitelistResult = Union[WhitelistAllowed, WhitelistBlocked]


class CommandWhitelist:
    """Strict outbound safety allowlist for Sony WH-1000XM5 MDR V2 commands.

    Explicitly blocks OTA firmware updates (`0x30..0x3F`), factory reset
    (`0xF8 0x09`), remote reboot (`0x98 0x00 0x16`), legacy V1 NC optimizer
    (`0x84`), Table 2 unpair (`0x3C 0x00|0x02 0x02`), and any unknown write.
    """

    VALID_EQ_PRESET_CODES = frozenset({
        0x00,
        0x10, 0x11, 0x12, 0x13, 0x14, 0x15, 0x16, 0x17,
        0xA0, 0xA1, 0xA2,
    })
    VALID_CUSTOM_EQ_SLOTS = frozenset({0xA0, 0xA1, 0xA2})
    VALID_VOICE_ASSISTANT_CODES = frozenset({0x30, 0x31, 0x32, 0xFF})
    VALID_QUICK_ACCESS_CODES = frozenset({0x00, 0x01, 0x02})

    @classmethod
    def validate_outbound(
        cls,
        payload: bytes | bytearray,
        data_type: int = DATA_TYPE_MDR_T1,
    ) -> WhitelistResult:
        p = bytes(payload)
        if data_type == DATA_TYPE_ACK:
            if len(p) == 0:
                return WhitelistAllowed("ACK")
            return WhitelistBlocked("ACK", "ACK frame must carry an empty payload")

        if not p:
            return WhitelistBlocked("EMPTY", "Data frame cannot have an empty payload")

        if data_type == DATA_TYPE_MDR_T1:
            return cls._validate_table1(p)
        if data_type == DATA_TYPE_MDR_T2:
            return cls._validate_table2(p)
        return WhitelistBlocked(
            f"UNKNOWN_TYPE_0x{to_hex_byte(data_type)}",
            f"Unsupported V2 frame dataType 0x{to_hex_byte(data_type)}",
        )

    @classmethod
    def _validate_table1(cls, p: bytes) -> WhitelistResult:
        cmd = p[0]
        sub = p[1] if len(p) > 1 else -1

        # 1. Explicit hard-block rules for dangerous commands
        if 0x30 <= cmd <= 0x3F:
            return WhitelistBlocked(
                f"UPDT_0x{to_hex_byte(cmd)}",
                "OTA / firmware update commands (0x30..0x3F) are strictly prohibited",
            )
        if cmd == 0xF8 and sub == 0x09:
            return WhitelistBlocked(
                "FACTORY_RESET_SET",
                "Factory reset command (0xF8 0x09) is strictly prohibited",
            )
        if cmd == 0x98 and len(p) >= 3 and p[1] == 0x00 and p[2] == 0x16:
            return WhitelistBlocked(
                "SYSTEM_CONTROL_REBOOT",
                "Remote reboot command (0x98 0x00 0x16) is strictly prohibited",
            )
        if cmd == 0x84:
            return WhitelistBlocked(
                "NC_OPTIMIZER_START",
                "Legacy V1 NC optimizer command (0x84) is blocked on V2 devices",
            )

        # 2. Strict allowlist of safe WH-1000XM5 V2 Table 1 commands
        if cmd == 0x00:
            return (
                WhitelistAllowed("CONNECT_GET_PROTOCOL_INFO")
                if len(p) == 2 and sub == 0x00
                else WhitelistBlocked("CONNECT_0x00", "Only 00 00 protocol info request is allowed")
            )
        if cmd == 0x02:
            return (
                WhitelistAllowed("CONNECT_GET_CAPABILITY_INFO")
                if len(p) == 2 and sub == 0x00
                else WhitelistBlocked("CONNECT_0x02", "Only 02 00 device capability info request is allowed")
            )
        if cmd == 0x04:
            return (
                WhitelistAllowed("CONNECT_GET_DEVICE_INFO")
                if len(p) == 2 and sub in (0x01, 0x02, 0x03)
                else WhitelistBlocked("CONNECT_0x04", "Unsupported device info inquiry subtype")
            )
        if cmd == 0x06:
            return (
                WhitelistAllowed("CONNECT_GET_SUPPORT_FUNCTION_T1")
                if len(p) == 2 and sub == 0x00
                else WhitelistBlocked("CONNECT_0x06", "Only 06 00 support function inquiry is allowed")
            )
        if cmd == 0x12:
            return (
                WhitelistAllowed("COMMON_GET_AUDIO_CODEC")
                if len(p) == 2 and sub == 0x02
                else WhitelistBlocked("COMMON_0x12", "Only 12 02 audio codec inquiry is allowed")
            )
        if cmd == 0x22:
            return (
                WhitelistAllowed("POWER_GET_BATTERY")
                if len(p) == 2 and sub in (0x00, 0x08)
                else WhitelistBlocked("POWER_0x22", "Only V2 battery inquiry (22 00 / 22 08) is allowed")
            )
        if cmd == 0x24:
            return (
                WhitelistAllowed("POWER_SET_OFF")
                if len(p) == 3 and sub == 0x03 and p[2] == 0x01
                else WhitelistBlocked("POWER_0x24", "Only explicit user power-off (24 03 01) is allowed")
            )
        if cmd == 0x26:
            return (
                WhitelistAllowed("POWER_GET_AUTO_POWER_OFF")
                if len(p) == 2 and sub == 0x05
                else WhitelistBlocked("POWER_0x26", "Unsupported auto power off GET subtype")
            )
        if cmd == 0x28:
            if (
                len(p) == 4
                and sub == 0x05
                and p[2] in (0x10, 0x11)
                and p[3] == 0
            ):
                return WhitelistAllowed("POWER_SET_AUTO_POWER_OFF")
            return WhitelistBlocked("POWER_0x28", "Invalid auto power off SET payload or value")
        if cmd == 0x50:
            return (
                WhitelistAllowed("EQEBB_GET_CAPABILITY")
                if len(p) == 3 and sub == 0x00 and p[2] == 0x01
                else WhitelistBlocked("EQEBB_0x50", "Unsupported EQ capability inquiry")
            )
        if cmd == 0x52:
            return (
                WhitelistAllowed("EQEBB_GET_STATUS")
                if len(p) == 2 and sub == 0x00
                else WhitelistBlocked("EQEBB_0x52", "Unsupported EQ status inquiry")
            )
        if cmd == 0x56:
            return (
                WhitelistAllowed("EQEBB_GET_PARAM")
                if len(p) == 2 and sub == 0x00
                else WhitelistBlocked("EQEBB_0x56", "Only V2 EQ inquiry (56 00) is allowed")
            )
        if cmd == 0x58:
            return cls._validate_eq_set(p)
        if cmd == 0x66:
            if len(p) == 2 and sub in (0x15, 0x17, 0x30):
                return WhitelistAllowed("NCASM_GET_BUTTON_CYCLE" if sub == 0x30 else "NCASM_GET_PARAM")
            return WhitelistBlocked("NCASM_0x66", "Unsupported NC/ASM GET subtype")
        if cmd == 0x68:
            return cls._validate_ncasm_set(p)
        if cmd == 0x94:
            return (
                WhitelistAllowed("ALERT_ENABLE_FIXED_MESSAGE")
                if len(p) == 3 and sub == 0x00 and p[2] == 0x00
                else WhitelistBlocked("ALERT_0x94", "Only fixed-message alert subscription (94 00 00) is allowed")
            )
        if cmd == 0x98:
            if len(p) == 4 and sub == 0x00 and p[2] in (0x06, 0x07, 0x70) and p[3] in (0x00, 0x01):
                return WhitelistAllowed("ALERT_SET_MULTIPOINT_CONFIRM")
            return WhitelistBlocked("SYSTEM_CONTROL_0x98", "Blocked non-whitelisted system control write (0x98)")
        if cmd == 0xA6:
            return (
                WhitelistAllowed("PLAYBACK_GET_VOLUME")
                if len(p) == 2 and sub == 0x20
                else WhitelistBlocked("PLAYBACK_0xA6", "Unsupported playback GET subtype")
            )
        if cmd == 0xD0:
            return (
                WhitelistAllowed("GS_GET_CAPABILITY")
                if len(p) == 3 and 0xD1 <= sub <= 0xD4 and p[2] == 0x01
                else WhitelistBlocked("GS_0xD0", "Unsupported general setting capability inquiry")
            )
        if cmd == 0xD6:
            return (
                WhitelistAllowed("GS_GET_PARAM")
                if len(p) == 2 and 0xD1 <= sub <= 0xD4
                else WhitelistBlocked("GS_0xD6", "Unsupported general setting GET slot")
            )
        if cmd == 0xD8:
            if len(p) == 4 and 0xD1 <= sub <= 0xD4 and p[2] == 0x00 and p[3] in (0x00, 0x01):
                return WhitelistAllowed("GS_SET_PARAM_BOOLEAN")
            return WhitelistBlocked("GS_0xD8", "Invalid general setting boolean SET payload")
        if cmd == 0xE0:
            return (
                WhitelistAllowed("AUDIO_GET_DSEE_CAPABILITY")
                if len(p) == 2 and sub == 0x01
                else WhitelistBlocked("AUDIO_0xE0", "Unsupported audio capability inquiry")
            )
        if cmd == 0xE2:
            return (
                WhitelistAllowed("AUDIO_GET_DSEE_STATUS")
                if len(p) == 2 and sub == 0x01
                else WhitelistBlocked("AUDIO_0xE2", "Unsupported audio status inquiry")
            )
        if cmd == 0xE6:
            if len(p) == 2 and sub in (0x00, 0x01, 0x02):
                return WhitelistAllowed("AUDIO_GET_DSEE" if sub == 0x01 else "AUDIO_GET_CONNECTION_QUALITY")
            return WhitelistBlocked("AUDIO_0xE6", "Unsupported audio parameter GET subtype")
        if cmd == 0xE8:
            if len(p) == 3 and sub in (0x00, 0x01, 0x02) and p[2] in (0x00, 0x01):
                return WhitelistAllowed("AUDIO_SET_DSEE" if sub == 0x01 else "AUDIO_SET_CONNECTION_QUALITY")
            return WhitelistBlocked("AUDIO_0xE8", "Invalid audio parameter SET payload")
        if cmd == 0xF0:
            return (
                WhitelistAllowed("SYSTEM_GET_CAPABILITY")
                if len(p) == 2 and sub in (0x03, 0x0D)
                else WhitelistBlocked("SYSTEM_0xF0", "Unsupported system capability GET")
            )
        if cmd == 0xF6:
            return (
                WhitelistAllowed("SYSTEM_GET_PARAM")
                if len(p) == 2 and sub in (0x01, 0x03, 0x04, 0x0C, 0x0D)
                else WhitelistBlocked("SYSTEM_0xF6", "Unsupported system parameter GET subtype")
            )
        if cmd == 0xF8:
            return cls._validate_system_set(p)
        if cmd == 0xFA:
            return (
                WhitelistAllowed("SYSTEM_GET_EXT_PARAM")
                if len(p) == 2 and sub in (0x03, 0x0C)
                else WhitelistBlocked("SYSTEM_0xFA", "Unsupported extended system GET subtype")
            )
        if cmd == 0xFC:
            return cls._validate_system_ext_set(p)

        return WhitelistBlocked(
            f"UNKNOWN_T1_0x{to_hex_byte(cmd)}",
            f"Command 0x{to_hex_byte(cmd)} is not on the WH-1000XM5 V2 safety allowlist",
        )

    @classmethod
    def _validate_eq_set(cls, p: bytes) -> WhitelistResult:
        if len(p) < 4 or p[1] != 0x00:
            return WhitelistBlocked("EQEBB_SET", "Invalid V2 EQ SET header")
        preset = p[2]
        count = p[3]
        if count == 0 and len(p) == 4 and preset in cls.VALID_EQ_PRESET_CODES:
            return WhitelistAllowed("EQEBB_SET_PRESET")
        if (
            count == 6
            and len(p) == 10
            and preset in cls.VALID_CUSTOM_EQ_SLOTS
            and all(0 <= p[i] <= 20 for i in range(4, 10))
        ):
            return WhitelistAllowed("EQEBB_SET_CUSTOM_BANDS")
        return WhitelistBlocked("EQEBB_SET", "EQ preset/band count/range out of safe WH-1000XM5 bounds")

    @classmethod
    def _validate_ncasm_set(cls, p: bytes) -> WhitelistResult:
        if len(p) < 2:
            return WhitelistBlocked("NCASM_SET", "Truncated NC/ASM SET payload")
        sub = p[1]
        if sub in (0x15, 0x17):
            if len(p) != 7:
                return WhitelistBlocked("NCASM_SET", "V2 NC/ASM SET must be 7 bytes")
            change_status, total_effect, mode, focus_voice, level = p[2], p[3], p[4], p[5], p[6]
            if (
                change_status in (0, 1)
                and total_effect in (0, 1)
                and mode in (0, 1)
                and focus_voice in (0, 1)
                and 1 <= level <= 20
            ):
                return WhitelistAllowed("NCASM_SET_PARAM")
            return WhitelistBlocked(
                "NCASM_SET",
                "NC/ASM parameters out of valid WH-1000XM5 range (level must be 1..20)",
            )
        if sub == 0x30:
            if len(p) == 3 and 0x01 <= p[2] <= 0x04:
                return WhitelistAllowed("NCASM_SET_BUTTON_CYCLE")
            return WhitelistBlocked("NCASM_SET_BUTTON_CYCLE", "Invalid NC/AMB button cycle code")
        return WhitelistBlocked("NCASM_SET", f"Unsupported NC/ASM SET subtype 0x{to_hex_byte(sub)}")

    @classmethod
    def _validate_system_set(cls, p: bytes) -> WhitelistResult:
        if len(p) < 3:
            return WhitelistBlocked("SYSTEM_SET", "Truncated 0xF8 system SET payload")
        sub = p[1]
        if sub == 0x01:
            return (
                WhitelistAllowed("SYSTEM_SET_PAUSE_WHEN_REMOVED")
                if len(p) == 3 and p[2] in (0, 1)
                else WhitelistBlocked("SYSTEM_SET_PAUSE_WHEN_REMOVED", "Invalid pause-when-removed payload")
            )
        if sub == 0x04:
            return (
                WhitelistAllowed("SYSTEM_SET_VOICE_ASSISTANT")
                if len(p) == 3 and p[2] in cls.VALID_VOICE_ASSISTANT_CODES
                else WhitelistBlocked("SYSTEM_SET_VOICE_ASSISTANT", "Invalid voice assistant mode code")
            )
        if sub == 0x0C:
            return (
                WhitelistAllowed("SYSTEM_SET_SPEAK_TO_CHAT_ENABLED")
                if len(p) == 4 and p[2] in (0, 1) and p[3] == 0x01
                else WhitelistBlocked("SYSTEM_SET_SPEAK_TO_CHAT_ENABLED", "Invalid Speak-to-Chat enabled payload")
            )
        if sub == 0x0D:
            if (
                len(p) == 5
                and p[2] == 0x02
                and p[3] in cls.VALID_QUICK_ACCESS_CODES
                and p[4] in cls.VALID_QUICK_ACCESS_CODES
            ):
                return WhitelistAllowed("SYSTEM_SET_QUICK_ACCESS")
            return WhitelistBlocked("SYSTEM_SET_QUICK_ACCESS", "Invalid Quick Access slot codes")
        return WhitelistBlocked("SYSTEM_SET_0xF8", f"Blocked non-whitelisted 0xF8 subtype 0x{to_hex_byte(sub)}")

    @classmethod
    def _validate_system_ext_set(cls, p: bytes) -> WhitelistResult:
        if len(p) < 2:
            return WhitelistBlocked("SYSTEM_EXT_SET", "Truncated 0xFC payload")
        sub = p[1]
        if sub == 0x0C:
            if len(p) == 4 and 0 <= p[2] <= 2 and 0 <= p[3] <= 3:
                return WhitelistAllowed("SYSTEM_SET_SPEAK_TO_CHAT_CONFIG")
            return WhitelistBlocked("SYSTEM_SET_SPEAK_TO_CHAT_CONFIG", "Invalid Speak-to-Chat sensitivity/duration")
        if sub == 0x03:
            if (
                len(p) == 7
                and p[2] == 0x01
                and p[3] in (0x00, 0x35)
                and p[4] == 0x01
                and p[5] == 0x00
                and 0x01 <= p[6] <= 0x04
            ):
                return WhitelistAllowed("SYSTEM_SET_NC_AMB_BUTTON_MODE")
            return WhitelistBlocked("SYSTEM_SET_NC_AMB_BUTTON_MODE", "Invalid NC/AMB button mode payload")
        return WhitelistBlocked("SYSTEM_EXT_SET_0xFC", f"Blocked non-whitelisted 0xFC subtype 0x{to_hex_byte(sub)}")

    @classmethod
    def _validate_table2(cls, p: bytes) -> WhitelistResult:
        cmd = p[0]
        sub = p[1] if len(p) > 1 else -1

        if cmd == 0x3C and len(p) >= 3 and sub in (0x00, 0x02) and p[2] == 0x02:
            return WhitelistBlocked(
                "T2_PERI_UNPAIR",
                "Unpairing devices over Table 2 (0x3C .. 0x02) is blocked",
            )

        if cmd == 0x06:
            return (
                WhitelistAllowed("T2_GET_SUPPORT_FUNCTION")
                if len(p) == 2 and sub == 0x00
                else WhitelistBlocked("T2_0x06", "Only T2 06 00 support function inquiry is allowed")
            )
        if cmd == 0x36:
            return (
                WhitelistAllowed("T2_PERI_GET_PARAM")
                if len(p) == 2 and sub in (0x00, 0x01, 0x02)
                else WhitelistBlocked("T2_0x36", "Unsupported T2 peripheral GET subtype")
            )
        if cmd == 0x38:
            return (
                WhitelistAllowed("T2_PERI_SET_AUTO_SOURCE_SWITCH")
                if len(p) == 3 and sub == 0x01 and p[2] in (0, 1)
                else WhitelistBlocked("T2_0x38", "Only auto-source-switch toggle (38 01 00|01) is allowed")
            )
        if cmd == 0x3C:
            if len(p) == 19 and sub == 0x01 and cls._is_ascii_mac(p, 2):
                return WhitelistAllowed("T2_PERI_SOURCE_SWITCH")
            return WhitelistBlocked("T2_0x3C", "Only safe active-audio source switch (3C 01 <MAC>) is allowed")
        if cmd == 0x46:
            return (
                WhitelistAllowed("T2_VOICE_GUIDANCE_GET")
                if len(p) == 2 and sub in (0x01, 0x20)
                else WhitelistBlocked("T2_0x46", "Unsupported voice guidance GET subtype")
            )
        if cmd == 0x48:
            if sub == 0x01:
                return (
                    WhitelistAllowed("T2_VOICE_GUIDANCE_SET_ENABLED")
                    if len(p) == 3 and p[2] in (0, 1)
                    else WhitelistBlocked("T2_VOICE_GUIDANCE_SET", "Invalid voice guidance toggle payload")
                )
            if sub == 0x20:
                if len(p) == 4 and p[3] == 0x00:
                    signed_vol = p[2] - 256 if p[2] >= 128 else p[2]
                    if -2 <= signed_vol <= 2:
                        return WhitelistAllowed("T2_VOICE_GUIDANCE_SET_VOLUME")
                return WhitelistBlocked("T2_VOICE_GUIDANCE_SET_VOLUME", "Voice guidance volume must be in -2..+2")
            return WhitelistBlocked("T2_0x48", "Unsupported voice guidance SET subtype")

        return WhitelistBlocked(
            f"UNKNOWN_T2_0x{to_hex_byte(cmd)}",
            f"Table 2 command 0x{to_hex_byte(cmd)} is not on the safety allowlist",
        )

    @staticmethod
    def _is_ascii_mac(data: bytes, offset: int) -> bool:
        if offset + 17 > len(data):
            return False
        for i in range(17):
            c = data[offset + i]
            if i % 3 == 2:
                if c != ord(":"):
                    return False
            else:
                if not (
                    ord("0") <= c <= ord("9")
                    or ord("A") <= c <= ord("F")
                    or ord("a") <= c <= ord("f")
                ):
                    return False
        return True


# ---------------------------------------------------------------------------
# Parsed Inbound V2 Events
# ---------------------------------------------------------------------------


@dataclass(frozen=True)
class ProtocolInfoEvent:
    is_v2: bool
    raw_version_hex: str


@dataclass(frozen=True)
class ModelNameEvent:
    name: str


@dataclass(frozen=True)
class FirmwareVersionEvent:
    version: str


@dataclass(frozen=True)
class BatteryStatusEvent:
    level: int
    is_charging: bool


@dataclass(frozen=True)
class AudioCodecEvent:
    codec: AudioCodec


@dataclass(frozen=True)
class AmbientSoundEvent:
    mode: AmbientSoundMode
    level: int
    focus_on_voice: bool
    inquired_type: int


@dataclass(frozen=True)
class EqualizerEvent:
    preset: EqPreset
    bands: List[int]
    clear_bass: int


@dataclass(frozen=True)
class DseeEvent:
    enabled: bool


@dataclass(frozen=True)
class ConnectionQualityEvent:
    mode: ConnectionQualityMode


@dataclass(frozen=True)
class SpeakToChatEnabledEvent:
    enabled: bool


@dataclass(frozen=True)
class SpeakToChatConfigEvent:
    sensitivity: SpeakToChatSensitivity
    duration: SpeakToChatDuration


@dataclass(frozen=True)
class MultipointDeviceInfo:
    mac_address: str
    name: str
    is_connected: bool
    is_playing_audio: bool
    is_locked: bool = False

    def to_dict(self) -> dict:
        return {
            "macAddress": self.mac_address,
            "name": self.name,
            "isConnected": self.is_connected,
            "isPlayingAudio": self.is_playing_audio,
            "isLocked": self.is_locked,
        }

    @classmethod
    def from_dict(cls, data: dict) -> "MultipointDeviceInfo":
        return cls(
            mac_address=str(data.get("macAddress", "")),
            name=str(data.get("name", "")),
            is_connected=bool(data.get("isConnected", False)),
            is_playing_audio=bool(data.get("isPlayingAudio", False)),
            is_locked=bool(data.get("isLocked", False)),
        )


@dataclass(frozen=True)
class MultipointDeviceListEvent:
    devices: List[MultipointDeviceInfo]
    active_mac: Optional[str]


@dataclass(frozen=True)
class AutoPowerOffEvent:
    mode: AutoPowerOffMode


@dataclass(frozen=True)
class NcAmbButtonFunctionEvent:
    function: NcAmbButtonFunction


@dataclass(frozen=True)
class PauseWhenTakenOffEvent:
    enabled: bool


@dataclass(frozen=True)
class VoiceAssistantEvent:
    mode: VoiceAssistantMode


@dataclass(frozen=True)
class QuickAccessEvent:
    double_press: QuickAccessSlot
    triple_press: QuickAccessSlot


@dataclass(frozen=True)
class VoiceGuidanceEnabledEvent:
    enabled: bool


@dataclass(frozen=True)
class VoiceGuidanceVolumeEvent:
    volume: int


@dataclass(frozen=True)
class AutoSourceSwitchEvent:
    enabled: bool


@dataclass(frozen=True)
class SourceSwitchResultEvent:
    mac_address: str
    result_code: int


@dataclass(frozen=True)
class FixedMessageAlertEvent:
    message_type: int
    action_type: int


@dataclass(frozen=True)
class GeneralSettingStatusEvent:
    slot: int
    enabled: bool


ParsedV2Event = Union[
    ProtocolInfoEvent,
    ModelNameEvent,
    FirmwareVersionEvent,
    BatteryStatusEvent,
    AudioCodecEvent,
    AmbientSoundEvent,
    EqualizerEvent,
    DseeEvent,
    ConnectionQualityEvent,
    SpeakToChatEnabledEvent,
    SpeakToChatConfigEvent,
    MultipointDeviceListEvent,
    AutoPowerOffEvent,
    NcAmbButtonFunctionEvent,
    PauseWhenTakenOffEvent,
    VoiceAssistantEvent,
    QuickAccessEvent,
    VoiceGuidanceEnabledEvent,
    VoiceGuidanceVolumeEvent,
    AutoSourceSwitchEvent,
    SourceSwitchResultEvent,
    FixedMessageAlertEvent,
    GeneralSettingStatusEvent,
]


# ---------------------------------------------------------------------------
# WH-1000XM5 V2 Command Builders & Frame Parsers
# ---------------------------------------------------------------------------


class Xm5V2Protocol:
    """Sony WH-1000XM5 MDR V2 command builders and inbound frame parsers."""

    # --- 1. Handshake & Device Info ---

    @staticmethod
    def get_protocol_info() -> V2Command:
        return V2Command(DATA_TYPE_MDR_T1, b"\x00\x00", "CONNECT_GET_PROTOCOL_INFO", "Query MDR V2 protocol version")

    @staticmethod
    def get_model_name() -> V2Command:
        return V2Command(DATA_TYPE_MDR_T1, b"\x04\x01", "CONNECT_GET_MODEL_NAME", "Query headphone model name")

    @staticmethod
    def get_firmware_version() -> V2Command:
        return V2Command(DATA_TYPE_MDR_T1, b"\x04\x02", "CONNECT_GET_FW_VERSION", "Query firmware version")

    @staticmethod
    def get_support_functions_t1() -> V2Command:
        return V2Command(DATA_TYPE_MDR_T1, b"\x06\x00", "CONNECT_GET_SUPPORT_FUNCTION_T1", "Query T1 capabilities")

    @staticmethod
    def get_support_functions_t2() -> V2Command:
        return V2Command(DATA_TYPE_MDR_T2, b"\x06\x00", "CONNECT_GET_SUPPORT_FUNCTION_T2", "Query T2 capabilities")

    @staticmethod
    def enable_fixed_message_alerts() -> V2Command:
        return V2Command(DATA_TYPE_MDR_T1, b"\x94\x00\x00", "ALERT_ENABLE_FIXED_MESSAGE", "Enable fixed-message alerts")

    # --- 2. Battery & Codec ---

    @staticmethod
    def get_battery() -> V2Command:
        return V2Command(DATA_TYPE_MDR_T1, b"\x22\x00", "POWER_GET_BATTERY", "Query battery level & charging")

    @staticmethod
    def get_audio_codec() -> V2Command:
        return V2Command(DATA_TYPE_MDR_T1, b"\x12\x02", "COMMON_GET_AUDIO_CODEC", "Query active A2DP audio codec")

    # --- 3. Ambient Sound Control (NC / AMB 0-20 + Focus on Voice) ---

    @staticmethod
    def get_ambient_sound(inquired_type: int = NCASM_INQUIRED_TYPE_XM5) -> V2Command:
        return V2Command(
            DATA_TYPE_MDR_T1,
            bytes([0x66, inquired_type & 0xFF]),
            "NCASM_GET_PARAM",
            f"Query NC/AMB state (type 0x{inquired_type & 0xFF:02X})",
        )

    @staticmethod
    def set_ambient_sound(
        mode: AmbientSoundMode,
        level: int = 12,
        focus_on_voice: bool = False,
        inquired_type: int = NCASM_INQUIRED_TYPE_XM5,
    ) -> V2Command:
        # WH-1000XM5 promotes level 0 to 1 on wire; clamp 1..20 just like Android.
        clamped_level = max(1, min(20, int(level)))
        total_effect = 0x00 if mode == AmbientSoundMode.OFF else 0x01
        nc_asm_mode = 0x01 if mode == AmbientSoundMode.AMBIENT_SOUND else 0x00
        voice_byte = 0x01 if focus_on_voice else 0x00
        payload = bytes([
            0x68,
            inquired_type & 0xFF,
            0x01,  # ValueChangeStatus.CHANGED
            total_effect,
            nc_asm_mode,
            voice_byte,
            clamped_level,
        ])
        return V2Command(
            DATA_TYPE_MDR_T1,
            payload,
            "NCASM_SET_PARAM",
            f"Set mode={mode.value}, level={clamped_level}, focusOnVoice={focus_on_voice}",
        )

    # --- 4. Equalizer (5-band + Clear Bass) & DSEE Extreme ---

    @staticmethod
    def get_equalizer() -> V2Command:
        return V2Command(DATA_TYPE_MDR_T1, b"\x56\x00", "EQEBB_GET_PARAM", "Query EQ preset & bands")

    @staticmethod
    def set_eq_preset(preset: EqPreset) -> V2Command:
        code = Xm5V2Protocol.encode_eq_preset(preset)
        return V2Command(
            DATA_TYPE_MDR_T1,
            bytes([0x58, 0x00, code, 0x00]),
            "EQEBB_SET_PRESET",
            f"Set EQ preset={preset.value}",
        )

    @staticmethod
    def set_custom_eq(
        bands: Sequence[int],
        clear_bass: int,
        slot_preset: EqPreset = EqPreset.MANUAL,
    ) -> V2Command:
        slot_map = {
            EqPreset.CUSTOM_1: 0xA1,
            EqPreset.CUSTOM_2: 0xA2,
        }
        target_slot = slot_map.get(slot_preset, 0xA0)
        norm_bands = [max(-10, min(10, int(bands[i]) if i < len(bands) else 0)) + 10 for i in range(5)]
        norm_cb = max(-10, min(10, int(clear_bass))) + 10
        payload = bytes([0x58, 0x00, target_slot, 0x06, norm_cb, *norm_bands])
        return V2Command(
            DATA_TYPE_MDR_T1,
            payload,
            "EQEBB_SET_CUSTOM_BANDS",
            f"Set custom EQ bands={list(bands)[:5]}, clearBass={clear_bass}",
        )

    @staticmethod
    def get_dsee_extreme() -> V2Command:
        return V2Command(DATA_TYPE_MDR_T1, b"\xE6\x01", "AUDIO_GET_DSEE", "Query DSEE Extreme state")

    @staticmethod
    def set_dsee_extreme(enabled: bool) -> V2Command:
        return V2Command(
            DATA_TYPE_MDR_T1,
            bytes([0xE8, 0x01, 0x01 if enabled else 0x00]),
            "AUDIO_SET_DSEE",
            f"Set DSEE Extreme={'AUTO' if enabled else 'OFF'}",
        )

    # --- 5. Speak-to-Chat ---

    @staticmethod
    def get_speak_to_chat_enabled() -> V2Command:
        return V2Command(DATA_TYPE_MDR_T1, b"\xF6\x0C", "SYSTEM_GET_SPEAK_TO_CHAT", "Query Speak-to-Chat toggle")

    @staticmethod
    def set_speak_to_chat_enabled(enabled: bool) -> V2Command:
        return V2Command(
            DATA_TYPE_MDR_T1,
            bytes([0xF8, 0x0C, 0x00 if enabled else 0x01, 0x01]),
            "SYSTEM_SET_SPEAK_TO_CHAT_ENABLED",
            f"Set Speak-to-Chat enabled={enabled}",
        )

    @staticmethod
    def get_speak_to_chat_config() -> V2Command:
        return V2Command(DATA_TYPE_MDR_T1, b"\xFA\x0C", "SYSTEM_GET_SPEAK_TO_CHAT_CONFIG", "Query Speak-to-Chat config")

    @staticmethod
    def set_speak_to_chat_config(
        sensitivity: SpeakToChatSensitivity,
        duration: SpeakToChatDuration,
    ) -> V2Command:
        return V2Command(
            DATA_TYPE_MDR_T1,
            bytes([
                0xFC,
                0x0C,
                Xm5V2Protocol.encode_speak_to_chat_sensitivity(sensitivity),
                Xm5V2Protocol.encode_speak_to_chat_duration(duration),
            ]),
            "SYSTEM_SET_SPEAK_TO_CHAT_CONFIG",
            f"Set Speak-to-Chat sensitivity={sensitivity.value}, duration={duration.value}",
        )

    # --- 6. Connection Quality ---

    @staticmethod
    def get_connection_quality() -> V2Command:
        return V2Command(DATA_TYPE_MDR_T1, b"\xE6\x00", "AUDIO_GET_CONNECTION_QUALITY", "Query connection quality")

    @staticmethod
    def set_connection_quality(mode: ConnectionQualityMode) -> V2Command:
        val = 0x00 if mode == ConnectionQualityMode.SOUND_QUALITY else 0x01
        return V2Command(
            DATA_TYPE_MDR_T1,
            bytes([0xE8, 0x00, val]),
            "AUDIO_SET_CONNECTION_QUALITY",
            f"Set connection quality={mode.value}",
        )

    # --- 7. Multipoint & Power Off ---

    @staticmethod
    def get_multipoint_devices() -> V2Command:
        return V2Command(DATA_TYPE_MDR_T2, b"\x36\x02", "T2_PERI_GET_DEVICES", "Query Multipoint connected devices")

    @staticmethod
    def switch_active_audio_device(mac_address: str) -> V2Command:
        normalized = mac_address.strip().upper()
        payload = bytes([0x3C, 0x01]) + normalized.encode("ascii")
        return V2Command(
            DATA_TYPE_MDR_T2,
            payload,
            "T2_PERI_SOURCE_SWITCH",
            f"Switch active audio source to {normalized}",
        )

    @staticmethod
    def set_auto_source_switch(enabled: bool) -> V2Command:
        return V2Command(
            DATA_TYPE_MDR_T2,
            bytes([0x38, 0x01, 0x01 if enabled else 0x00]),
            "T2_PERI_SET_AUTO_SWITCH",
            f"Set auto source switch={enabled}",
        )

    @staticmethod
    def power_off() -> V2Command:
        return V2Command(DATA_TYPE_MDR_T1, b"\x24\x03\x01", "POWER_SET_OFF", "Power off WH-1000XM5")

    # --- 8. Inbound RET / NTFY Parser ---

    @classmethod
    def parse_inbound(cls, frame: V2Frame) -> Optional[ParsedV2Event]:
        p = frame.payload
        if not p:
            return None
        if frame.data_type == DATA_TYPE_MDR_T1:
            return cls._parse_table1(p)
        if frame.data_type == DATA_TYPE_MDR_T2:
            return cls._parse_table2(p)
        return None

    @classmethod
    def _parse_table1(cls, p: bytes) -> Optional[ParsedV2Event]:
        cmd = p[0]
        sub = p[1] if len(p) > 1 else -1

        if cmd == 0x01:
            return ProtocolInfoEvent(is_v2=len(p) >= 8, raw_version_hex=to_hex_string(p))

        if cmd == 0x05 and len(p) >= 4:
            str_len = p[2]
            if 3 + str_len <= len(p):
                text = p[3 : 3 + str_len].decode("utf-8", errors="replace")
                if sub == 0x01:
                    return ModelNameEvent(text)
                if sub == 0x02:
                    return FirmwareVersionEvent(text)
            return None

        if cmd in (0x13, 0x15) and len(p) >= 3 and sub == 0x02:
            return AudioCodecEvent(cls.decode_audio_codec(p[2]))

        if cmd in (0x23, 0x25) and len(p) >= 4 and sub in (0x00, 0x08):
            if p[2] > 100:
                return None
            level = p[2]
            charging = p[3] in (0x01, 0x03)
            return BatteryStatusEvent(level=level, is_charging=charging)

        if cmd in (0x27, 0x29) and len(p) >= 4 and sub == 0x05:
            return AutoPowerOffEvent(cls.decode_auto_power_off(p[2]))

        if cmd in (0x57, 0x59) and len(p) >= 4 and sub == 0x00:
            preset = cls.decode_eq_preset(p[2])
            count = p[3]
            if cls.encode_eq_preset(preset) != p[2]:
                return None
            if count == 6 and len(p) >= 10 and max(p[4:10]) <= 20:
                clear_bass = max(-10, min(10, p[4] - 10))
                bands = [max(-10, min(10, p[i] - 10)) for i in range(5, 10)]
                return EqualizerEvent(preset=preset, bands=bands, clear_bass=clear_bass)
            if count or len(p) != 4 or p[2] >= 0xA0:
                return None
            return EqualizerEvent(
                preset=preset,
                bands=preset.default_bands,
                clear_bass=preset.default_clear_bass,
            )

        if cmd in (0x67, 0x69):
            if sub in (0x15, 0x17) and len(p) >= 7:
                total_effect = p[3]
                nc_asm_mode = p[4]
                focus_voice = p[-2] == 0x01
                level = max(0, min(20, p[-1]))
                if total_effect == 0x00:
                    mode = AmbientSoundMode.OFF
                elif nc_asm_mode == 0x01:
                    mode = AmbientSoundMode.AMBIENT_SOUND
                else:
                    mode = AmbientSoundMode.NOISE_CANCELING
                return AmbientSoundEvent(
                    mode=mode,
                    level=level,
                    focus_on_voice=focus_voice,
                    inquired_type=sub,
                )
            if sub == 0x30 and len(p) >= 3:
                return NcAmbButtonFunctionEvent(cls.decode_nc_amb_cycle(p[2]))
            return None

        if cmd == 0x99 and len(p) >= 4 and sub == 0x00:
            return FixedMessageAlertEvent(message_type=p[2], action_type=p[3])

        if cmd in (0xD7, 0xD9) and len(p) >= 4 and 0xD1 <= sub <= 0xD4:
            return GeneralSettingStatusEvent(slot=sub, enabled=(p[3] == 0x00))

        if cmd in (0xE7, 0xE9) and len(p) >= 3:
            val = p[2]
            if sub == 0x01:
                return DseeEvent(enabled=(val == 0x01))
            if sub in (0x00, 0x02):
                mode = (
                    ConnectionQualityMode.SOUND_QUALITY
                    if val == 0x00
                    else ConnectionQualityMode.STABLE_CONNECTION
                )
                return ConnectionQualityEvent(mode=mode)
            return None

        if cmd in (0xF7, 0xF9) and len(p) >= 3:
            if sub == 0x01:
                return PauseWhenTakenOffEvent(enabled=(p[2] == 0x00))
            if sub == 0x04:
                return VoiceAssistantEvent(cls.decode_voice_assistant(p[2]))
            if sub == 0x0C and len(p) >= 4:
                return SpeakToChatEnabledEvent(enabled=(p[2] == 0x00))
            if sub == 0x0D and len(p) >= 5 and p[2] == 0x02:
                return QuickAccessEvent(
                    double_press=cls.decode_quick_access_slot(p[3]),
                    triple_press=cls.decode_quick_access_slot(p[4]),
                )
            return None

        if cmd in (0xFB, 0xFD):
            if sub == 0x0C and len(p) >= 4:
                return SpeakToChatConfigEvent(
                    sensitivity=cls.decode_speak_to_chat_sensitivity(p[2]),
                    duration=cls.decode_speak_to_chat_duration(p[3]),
                )
            if sub == 0x03 and len(p) >= 7:
                return NcAmbButtonFunctionEvent(cls.decode_nc_amb_cycle(p[6]))
            return None

        return None

    @classmethod
    def _parse_table2(cls, p: bytes) -> Optional[ParsedV2Event]:
        cmd = p[0]
        sub = p[1] if len(p) > 1 else -1
        if cmd in (0x37, 0x39):
            if sub == 0x01 and len(p) >= 3:
                return AutoSourceSwitchEvent(enabled=(p[2] != 0x00))
            if sub in (0x00, 0x02):
                return cls._parse_multipoint_list(p, has_cod=(sub == 0x02))
        if cmd == 0x3D and sub == 0x01 and len(p) >= 20:
            mac = p[3:20].decode("ascii", errors="replace")
            return SourceSwitchResultEvent(mac_address=mac, result_code=p[2])
        if cmd in (0x47, 0x49):
            if sub == 0x01 and len(p) >= 3:
                return VoiceGuidanceEnabledEvent(enabled=(p[2] == 0x00))
            if sub == 0x20 and len(p) >= 3:
                signed_vol = p[2] - 256 if p[2] >= 128 else p[2]
                return VoiceGuidanceVolumeEvent(volume=max(-2, min(2, signed_vol)))
        return None

    @staticmethod
    def _parse_multipoint_list(p: bytes, has_cod: bool) -> Optional[MultipointDeviceListEvent]:
        if len(p) < 4:
            return None
        count = p[2]
        cursor = 3
        entries: List[Tuple[str, int, str]] = []
        min_hdr = 17 + 1 + (3 if has_cod else 0) + 1
        for _ in range(count):
            if cursor + min_hdr > len(p):
                return None
            mac = p[cursor : cursor + 17].decode("ascii", errors="replace")
            cursor += 17
            conn_slot = p[cursor]
            cursor += 1
            if has_cod:
                cursor += 3
            name_len = p[cursor]
            cursor += 1
            if cursor + name_len > len(p):
                return None
            name = p[cursor : cursor + name_len].decode("utf-8", errors="replace")
            cursor += name_len
            entries.append((mac, conn_slot, name))

        playback_slot = p[cursor] if cursor < len(p) else 0
        active_mac: Optional[str] = None
        devices: List[MultipointDeviceInfo] = []
        for mac, slot, name in entries:
            connected = slot != 0
            playing = connected and playback_slot != 0 and slot == playback_slot
            if playing:
                active_mac = mac
            devices.append(
                MultipointDeviceInfo(
                    mac_address=mac,
                    name=name.strip() or mac,
                    is_connected=connected,
                    is_playing_audio=playing,
                    is_locked=False,
                )
            )
        return MultipointDeviceListEvent(devices=devices, active_mac=active_mac)

    # --- Enum <-> Wire Byte Mapping Helpers ---

    @staticmethod
    def encode_eq_preset(preset: EqPreset) -> int:
        return {
            EqPreset.OFF: 0x00,
            EqPreset.BRIGHT: 0x10,
            EqPreset.EXCITED: 0x11,
            EqPreset.MELLOW: 0x12,
            EqPreset.RELAXED: 0x13,
            EqPreset.VOCAL: 0x14,
            EqPreset.TREBLE_BOOST: 0x15,
            EqPreset.BASS_BOOST: 0x16,
            EqPreset.SPEECH: 0x17,
            EqPreset.MANUAL: 0xA0,
            EqPreset.CUSTOM_1: 0xA1,
            EqPreset.CUSTOM_2: 0xA2,
        }[preset]

    @staticmethod
    def decode_eq_preset(code: int) -> EqPreset:
        return {
            0x00: EqPreset.OFF,
            0x10: EqPreset.BRIGHT,
            0x11: EqPreset.EXCITED,
            0x12: EqPreset.MELLOW,
            0x13: EqPreset.RELAXED,
            0x14: EqPreset.VOCAL,
            0x15: EqPreset.TREBLE_BOOST,
            0x16: EqPreset.BASS_BOOST,
            0x17: EqPreset.SPEECH,
            0xA0: EqPreset.MANUAL,
            0xA1: EqPreset.CUSTOM_1,
            0xA2: EqPreset.CUSTOM_2,
        }.get(code & 0xFF, EqPreset.OFF)

    @staticmethod
    def decode_audio_codec(code: int) -> AudioCodec:
        return {
            0x01: AudioCodec.SBC,
            0x02: AudioCodec.AAC,
            0x10: AudioCodec.LDAC,
        }.get(code & 0xFF, AudioCodec.UNKNOWN)

    @staticmethod
    def encode_speak_to_chat_sensitivity(sensitivity: SpeakToChatSensitivity) -> int:
        return {
            SpeakToChatSensitivity.AUTO: 0x00,
            SpeakToChatSensitivity.HIGH: 0x01,
            SpeakToChatSensitivity.LOW: 0x02,
        }[sensitivity]

    @staticmethod
    def decode_speak_to_chat_sensitivity(code: int) -> SpeakToChatSensitivity:
        return {
            0x01: SpeakToChatSensitivity.HIGH,
            0x02: SpeakToChatSensitivity.LOW,
        }.get(code & 0xFF, SpeakToChatSensitivity.AUTO)

    @staticmethod
    def encode_speak_to_chat_duration(duration: SpeakToChatDuration) -> int:
        return {
            SpeakToChatDuration.SHORT_5S: 0x00,
            SpeakToChatDuration.STANDARD_15S: 0x01,
            SpeakToChatDuration.LONG_30S: 0x02,
            SpeakToChatDuration.MANUAL: 0x03,
        }[duration]

    @staticmethod
    def decode_speak_to_chat_duration(code: int) -> SpeakToChatDuration:
        return {
            0x00: SpeakToChatDuration.SHORT_5S,
            0x02: SpeakToChatDuration.LONG_30S,
            0x03: SpeakToChatDuration.MANUAL,
        }.get(code & 0xFF, SpeakToChatDuration.STANDARD_15S)

    @staticmethod
    def decode_auto_power_off(code: int) -> AutoPowerOffMode:
        return {
            0x10: AutoPowerOffMode.OFF_WHEN_REMOVED,
            0x11: AutoPowerOffMode.DO_NOT_TURN_OFF,
        }.get(code & 0xFF, AutoPowerOffMode.UNKNOWN)

    @staticmethod
    def decode_voice_assistant(code: int) -> VoiceAssistantMode:
        return {
            0x30: VoiceAssistantMode.SYSTEM_DEFAULT,
            0x31: VoiceAssistantMode.GOOGLE_ASSISTANT,
            0x32: VoiceAssistantMode.ALEXA,
            0x33: VoiceAssistantMode.XIAOWEI,
            0xFF: VoiceAssistantMode.OFF,
        }.get(code & 0xFF, VoiceAssistantMode.UNKNOWN)

    @staticmethod
    def decode_quick_access_slot(code: int) -> QuickAccessSlot:
        return {
            0x01: QuickAccessSlot.SPOTIFY_TAP,
            0x02: QuickAccessSlot.ENDEL,
            0x00: QuickAccessSlot.NONE,
            0x07: QuickAccessSlot.QQ_MUSIC,
        }.get(code & 0xFF, QuickAccessSlot.UNKNOWN)

    @staticmethod
    def decode_nc_amb_cycle(code: int) -> NcAmbButtonFunction:
        return {
            0x02: NcAmbButtonFunction.NC_AMB,
            0x03: NcAmbButtonFunction.NC_OFF,
            0x04: NcAmbButtonFunction.AMB_OFF,
        }.get(code & 0xFF, NcAmbButtonFunction.NC_AMB_OFF)
