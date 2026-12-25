"""Pure-stdlib RFC 6455 WebSocket client & LAN Sync Client for XM5 Connect.

Works out-of-the-box on Python 3.13 with zero external packages required.
Connects to the Android XM5 Connect LAN WebSocket server (`ws://<phone-ip>:18556`).
"""

from __future__ import annotations

import base64
import hashlib
import os
import socket
import struct
import threading
import time
from dataclasses import dataclass
from typing import Any, Callable, Optional, Tuple
from urllib.parse import urlparse

from .sync_protocol import (
    ControlHandoffPayload,
    ControlHolder,
    ListeningSessionRecord,
    NotificationPayload,
    SessionSyncPayload,
    StateUpdatePayload,
    SyncEnvelope,
    SyncMessageType,
    build_command,
    build_control_handoff,
    build_session_sync,
    build_state_update,
    decode_sync_message,
)

WS_GUID = "258EAFA5-E914-47DA-95CA-C5AB0DC85B11"

try:
    import websockets as _websockets_pkg  # type: ignore  # noqa: F401

    HAS_WEBSOCKETS = True
except Exception:
    HAS_WEBSOCKETS = False


class WebSocketError(Exception):
    """Raised on RFC 6455 handshake or frame errors."""


def _recv_exact(sock: socket.socket, count: int) -> bytes:
    buf = bytearray()
    while len(buf) < count:
        chunk = sock.recv(count - len(buf))
        if not chunk:
            raise ConnectionError("WebSocket connection closed by peer")
        buf.extend(chunk)
    return bytes(buf)


def build_client_frame(opcode: int, payload: bytes) -> bytes:
    """Encode a masked RFC 6455 client-to-server frame."""
    header = bytearray()
    header.append(0x80 | (opcode & 0x0F))  # FIN=1
    length = len(payload)
    if length < 126:
        header.append(0x80 | length)  # MASK=1
    elif length < 65536:
        header.append(0x80 | 126)
        header.extend(struct.pack("!H", length))
    else:
        header.append(0x80 | 127)
        header.extend(struct.pack("!Q", length))

    mask_key = os.urandom(4)
    header.extend(mask_key)
    masked = bytes(b ^ mask_key[i & 3] for i, b in enumerate(payload))
    return bytes(header) + masked


def read_server_frame(sock: socket.socket) -> Tuple[int, bytes]:
    """Read a single RFC 6455 frame from a socket, handling fragmented continuations."""
    fragments = bytearray()
    first_opcode: Optional[int] = None

    while True:
        hdr = _recv_exact(sock, 2)
        fin = (hdr[0] & 0x80) != 0
        opcode = hdr[0] & 0x0F
        masked = (hdr[1] & 0x80) != 0
        length = hdr[1] & 0x7F

        if length == 126:
            length = struct.unpack("!H", _recv_exact(sock, 2))[0]
        elif length == 127:
            length = struct.unpack("!Q", _recv_exact(sock, 8))[0]

        mask_key = _recv_exact(sock, 4) if masked else b""
        data = _recv_exact(sock, length) if length > 0 else b""
        if masked:
            data = bytes(b ^ mask_key[i & 3] for i, b in enumerate(data))

        if opcode >= 0x08:
            # Control frame (close=8, ping=9, pong=10)
            return opcode, data

        if first_opcode is None:
            first_opcode = opcode
        fragments.extend(data)
        if fin:
            return first_opcode, bytes(fragments)


class StdlibWebSocketConnection:
    """Minimal, thread-safe RFC 6455 client connection using Python stdlib sockets."""

    def __init__(self, sock: socket.socket) -> None:
        self._sock = sock
        self._send_lock = threading.Lock()
        self._closed = False

    @classmethod
    def connect(cls, url: str, timeout: float = 5.0) -> "StdlibWebSocketConnection":
        parsed = urlparse(url)
        if parsed.scheme not in ("ws", "http"):
            raise WebSocketError(f"Only ws:// LAN URLs are supported (got '{parsed.scheme}')")
        host = parsed.hostname
        if not host:
            raise WebSocketError(f"Invalid WebSocket URL: {url}")
        port = parsed.port or 18556
        path = parsed.path or "/"
        if parsed.query:
            path = f"{path}?{parsed.query}"

        sock = socket.create_connection((host, port), timeout=timeout)
        try:
            key_bytes = os.urandom(16)
            ws_key = base64.b64encode(key_bytes).decode("ascii")
            req = (
                f"GET {path} HTTP/1.1\r\n"
                f"Host: {host}:{port}\r\n"
                f"Upgrade: websocket\r\n"
                f"Connection: Upgrade\r\n"
                f"Sec-WebSocket-Key: {ws_key}\r\n"
                f"Sec-WebSocket-Version: 13\r\n"
                f"User-Agent: XM5Connect-Windows/0.4\r\n"
                f"\r\n"
            )
            sock.sendall(req.encode("ascii"))

            response_buf = bytearray()
            while b"\r\n\r\n" not in response_buf:
                chunk = sock.recv(4096)
                if not chunk:
                    raise WebSocketError("Server closed connection during WebSocket handshake")
                response_buf.extend(chunk)
                if len(response_buf) > 16384:
                    raise WebSocketError("WebSocket handshake header too large")

            header_bytes = bytes(response_buf.split(b"\r\n\r\n", 1)[0])
            lines = header_bytes.decode("latin-1").split("\r\n")
            if not lines or "101" not in lines[0]:
                raise WebSocketError(f"WebSocket upgrade rejected: {lines[0] if lines else 'empty'}")

            headers = {}
            for line in lines[1:]:
                if ":" in line:
                    k, v = line.split(":", 1)
                    headers[k.strip().lower()] = v.strip()

            expected_accept = base64.b64encode(
                hashlib.sha1((ws_key + WS_GUID).encode("ascii")).digest()
            ).decode("ascii")
            actual_accept = headers.get("sec-websocket-accept", "")
            if actual_accept != expected_accept:
                raise WebSocketError("Invalid Sec-WebSocket-Accept from server")

            sock.settimeout(1.0)
            return cls(sock)
        except Exception:
            sock.close()
            raise

    def send_text(self, text: str) -> None:
        if self._closed:
            raise ConnectionError("WebSocket is closed")
        frame = build_client_frame(0x01, text.encode("utf-8"))
        with self._send_lock:
            self._sock.sendall(frame)

    def send_pong(self, payload: bytes = b"") -> None:
        if self._closed:
            return
        frame = build_client_frame(0x0A, payload)
        with self._send_lock:
            self._sock.sendall(frame)

    def recv_text(self) -> Optional[str]:
        """Receive next text message; handles ping/pong automatically. Returns None on timeout."""
        try:
            opcode, data = read_server_frame(self._sock)
        except socket.timeout:
            return None
        if opcode == 0x01:
            return data.decode("utf-8", errors="replace")
        if opcode == 0x09:  # Ping
            self.send_pong(data)
            return None
        if opcode == 0x08:  # Close
            self.close()
            raise ConnectionError("Peer sent WebSocket Close frame")
        return None

    def close(self) -> None:
        if self._closed:
            return
        self._closed = True
        try:
            with self._send_lock:
                self._sock.sendall(build_client_frame(0x08, b""))
        except Exception:
            pass
        try:
            self._sock.close()
        except Exception:
            pass


@dataclass
class WsSyncStatus:
    connected: bool = False
    url: str = ""
    last_error: str = ""
    last_message_type: str = ""
    messages_tx: int = 0
    messages_rx: int = 0

    def to_dict(self) -> dict:
        return {
            "connected": self.connected,
            "url": self.url,
            "lastError": self.last_error,
            "lastMessageType": self.last_message_type,
            "messagesTx": self.messages_tx,
            "messagesRx": self.messages_rx,
        }


class LanSyncClient:
    """Background LAN WebSocket client speaking the XM5 Connect 5-message sync protocol."""

    def __init__(
        self,
        on_state_update: Optional[Callable[[StateUpdatePayload, SyncEnvelope], None]] = None,
        on_notification: Optional[Callable[[NotificationPayload, SyncEnvelope], None]] = None,
        on_control_handoff: Optional[Callable[[ControlHandoffPayload, SyncEnvelope], None]] = None,
        on_session_sync: Optional[Callable[[SessionSyncPayload, SyncEnvelope], None]] = None,
        on_command: Optional[Callable[[Any, SyncEnvelope], None]] = None,
        on_status_change: Optional[Callable[[WsSyncStatus], None]] = None,
        auto_reconnect: bool = True,
    ) -> None:
        self._on_state_update = on_state_update
        self._on_notification = on_notification
        self._on_control_handoff = on_control_handoff
        self._on_session_sync = on_session_sync
        self._on_command = on_command
        self._on_status_change = on_status_change
        self._auto_reconnect = auto_reconnect

        self._lock = threading.RLock()
        self._conn: Optional[StdlibWebSocketConnection] = None
        self._stop_event = threading.Event()
        self._thread: Optional[threading.Thread] = None
        self._status = WsSyncStatus()

    @property
    def status(self) -> WsSyncStatus:
        with self._lock:
            return WsSyncStatus(**self._status.__dict__)

    @property
    def is_connected(self) -> bool:
        with self._lock:
            return self._status.connected and self._conn is not None

    def connect(self, url: str) -> None:
        normalized = url.strip()
        if not normalized.startswith("ws://"):
            normalized = f"ws://{normalized}"
        self.disconnect()
        with self._lock:
            self._status.url = normalized
            self._status.last_error = ""
            self._stop_event.clear()
        self._thread = threading.Thread(
            target=self._run_loop,
            args=(normalized,),
            name="xm5-ws-client",
            daemon=True,
        )
        self._thread.start()

    def disconnect(self) -> None:
        self._stop_event.set()
        with self._lock:
            conn = self._conn
            self._conn = None
            self._status.connected = False
        if conn is not None:
            conn.close()
        if self._thread is not None and self._thread.is_alive() and self._thread is not threading.current_thread():
            self._thread.join(timeout=2.0)
        self._notify_status()

    def send_raw(self, raw_json: str, msg_type: str = "") -> bool:
        with self._lock:
            conn = self._conn
            if conn is None or not self._status.connected:
                return False
        try:
            conn.send_text(raw_json)
            with self._lock:
                self._status.messages_tx += 1
                if msg_type:
                    self._status.last_message_type = f"TX:{msg_type}"
            self._notify_status()
            return True
        except Exception as exc:
            with self._lock:
                self._status.last_error = str(exc)
                self._status.connected = False
            conn.close()
            self._notify_status()
            return False

    def send_command(self, action: str, params: Optional[dict] = None) -> bool:
        return self.send_raw(build_command(action, params or {}), f"command:{action}")

    def send_control_handoff(
        self,
        target: ControlHolder,
        action: str = "request",
        reason: str = "desktop_user_request",
    ) -> bool:
        return self.send_raw(
            build_control_handoff(target=target, action=action, reason=reason),
            f"control_handoff:{target.value}",
        )

    def send_state_update(self, payload: StateUpdatePayload) -> bool:
        return self.send_raw(build_state_update(payload), "state_update")

    def send_session_sync(self, sessions: list[ListeningSessionRecord]) -> bool:
        return self.send_raw(build_session_sync(sessions, device="PC"), "session_sync")

    def _run_loop(self, url: str) -> None:
        backoff = 1.0
        while not self._stop_event.is_set():
            conn: Optional[StdlibWebSocketConnection] = None
            try:
                conn = StdlibWebSocketConnection.connect(url, timeout=4.0)
                with self._lock:
                    self._conn = conn
                    self._status.connected = True
                    self._status.last_error = ""
                backoff = 1.0
                self._notify_status()
                # Request immediate state snapshot from Android server
                self.send_command("request_state", {})

                while not self._stop_event.is_set():
                    raw = conn.recv_text()
                    if raw is None:
                        continue
                    self._handle_incoming_json(raw)
            except Exception as exc:
                with self._lock:
                    self._status.connected = False
                    self._status.last_error = str(exc)
                    if self._conn is conn:
                        self._conn = None
                if conn is not None:
                    conn.close()
                self._notify_status()
                if not self._auto_reconnect or self._stop_event.is_set():
                    break
                self._stop_event.wait(timeout=backoff)
                backoff = min(backoff * 2.0, 10.0)

    def _handle_incoming_json(self, raw: str) -> None:
        try:
            env, payload = decode_sync_message(raw)
        except Exception as exc:
            with self._lock:
                self._status.last_error = f"JSON decode error: {exc}"
            self._notify_status()
            return

        with self._lock:
            self._status.messages_rx += 1
            self._status.last_message_type = f"RX:{env.msg_type.value}"
        self._notify_status()

        if env.msg_type == SyncMessageType.STATE_UPDATE and self._on_state_update:
            self._on_state_update(payload, env)
        elif env.msg_type == SyncMessageType.NOTIFICATION and self._on_notification:
            self._on_notification(payload, env)
        elif env.msg_type == SyncMessageType.CONTROL_HANDOFF and self._on_control_handoff:
            self._on_control_handoff(payload, env)
        elif env.msg_type == SyncMessageType.SESSION_SYNC and self._on_session_sync:
            self._on_session_sync(payload, env)
        elif env.msg_type == SyncMessageType.COMMAND and self._on_command:
            self._on_command(payload, env)

    def _notify_status(self) -> None:
        if self._on_status_change:
            try:
                self._on_status_change(self.status)
            except Exception:
                pass
