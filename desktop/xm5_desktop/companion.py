"""One authenticated WebSocket to the Android companion, with explicit first pairing."""
from __future__ import annotations

import base64
import win32crypt
import win32cred
import pywintypes
import hashlib
import ipaddress
import json
import secrets
import socket
import ssl
import threading
from pathlib import Path
import traceback
import zlib
import time

from websockets.sync.client import connect
from websockets.exceptions import ConnectionClosed, WebSocketException
from zeroconf import IPVersion, ServiceBrowser, Zeroconf

from .bt_client import WindowsRfcommBackend
from .settings import QUERIES, REPLIES
from .v2_protocol import V2Command, V2Frame, Xm5V2Protocol

SERVICE = "_xm5sync._tcp.local."


def local_ip(text):
    try:
        ip = ipaddress.IPv4Address(text)
    except ipaddress.AddressValueError:
        return False
    return ip.is_private and not (ip.is_loopback or ip.is_unspecified or ip.is_reserved)


def decode_packet(msg):
    table = msg.get("table")
    data = msg.get("data")
    if table not in (12, 14) or not isinstance(data, str) or not 4 <= len(data) <= 4096:
        raise ValueError("无效的耳机数据")
    return V2Frame(table, 0, bytes.fromhex(data))


def query_for(frame):
    for key, query in QUERIES.items():
        if query.data_type != frame.data_type:
            continue
        if frame.payload == query.payload:
            return key
        if key in {"battery", "model", "firmware", "codec"}:
            continue
        write = b"\x3c\x01" if key == "devices" else bytes([query.payload[0]+2, query.payload[1]])
        if frame.payload[:2] == write:
            return key
    return None


def state_signature(reports):
    # Include the query header, not the reply/notification opcode. Only the
    # two authorized peers compare these values. No song or device names here.
    crc = 0
    for header, value in sorted((QUERIES[k].payload, v) for k, v in reports.items() if k in QUERIES):
        crc = zlib.crc32(header + len(value).to_bytes(2, "big") + value, crc)
    return crc


class PhoneHeadset(WindowsRfcommBackend):
    """Reuse the parser, whitelist and readback checks, with the phone sending the commands."""

    def __init__(self, send):
        super().__init__()
        self.send = send
        self.request = 0
        self.result = None
        self._state.backend_mode = "PHONE_RELAY"

    def receive(self, frame, *, snapshot=False):
        if (frame.data_type, frame.payload[:2]) not in REPLIES:
            raise ValueError("不是支持的耳机状态")
        event = Xm5V2Protocol.parse_inbound(frame)
        if event is None:
            return
        with self._report_changed:
            if snapshot and self._waiting_for:
                # A reconciliation packet must never confirm a live GET.
                return
            self.accept_report(frame, event)
            if "ambient" in self._reports:
                self._state.connection_state = "CONNECTED"

    def disconnect(self):
        with self._report_changed:
            self._state.connection_state = "DISCONNECTED"
            self._reports.clear()
            self.received.clear()
            self.generation += 1
            self.request += 1
            self.result = None
            self._waiting_for = None
            self._report_changed.notify_all()

    def finished(self, msg):
        with self._report_changed:
            if msg.get("id") == self.request:
                self.result = msg.get("ok") is True
                self._report_changed.notify_all()

    def _exchange(self, command):
        query = next((k for k, q in QUERIES.items() if
                      (q.data_type, q.payload) == (command.data_type, command.payload)), None)
        with self._report_changed:
            if self._state.connection_state != "CONNECTED":
                return False, "手机设置连接不可用"
            if query:
                self._waiting_for = query
            self.request += 1
            self.result = None
            generation = self.generation
            if not self.send("command", id=self.request, table=command.data_type, data=command.payload.hex()):
                return False, "协同已断开"
            self._report_changed.wait_for(
                lambda: self.result is not None or generation != self.generation,
                timeout=6.0,
            )
            if generation != self.generation or not self.result or self._state.connection_state != "CONNECTED":
                return False, "手机未确认操作，未重发设置"
            if query and self._waiting_for is not None:
                # The readback can be delivered just after its completion packet.
                self._report_changed.wait_for(
                    lambda: self._waiting_for is None or self.generation != generation, timeout=.45)
                if generation != self.generation or self._waiting_for is not None:
                    return False, "未收到新的耳机回读"
            return True, "已由耳机确认"


class Companion:
    def __init__(self, prefs, emit):
        self.prefs = prefs
        self.emit = emit
        self.remote = PhoneHeadset(self.send)
        self.ws = None
        self.online = False
        self.checks_enabled = False
        self.stop = threading.Event()
        self.wake = threading.Event()
        self.thread = None
        self.repair = False
        self.pairing = False
        self.accepted = False
        self.authorization_lost = False
        self.pin = prefs.value("phonePin", "")
        self.host = prefs.value("phoneHost", "")
        # Protect credentials from the first local test build on upgrade.
        if prefs.contains("phoneToken"):
            self.save_token(prefs.value("phoneToken"))
            prefs.remove("phoneToken")
            prefs.sync()
        self.candidates = {}
        self.zc = None
        self.browser = None
        self.qr_cancel = threading.Event()

    def save_token(self, token):
        protected = win32crypt.CryptProtectData(token.encode("ascii"), "XM5 Connect", None, None, None, 1)
        self.prefs.setValue("phoneCredential", base64.b64encode(protected).decode("ascii"))

    def stored_token(self, use_backup=False):
        # The vault survives a reset or rollback of the UI's INI file. Its key
        # belongs to this Windows user and the previously verified phone only.
        try:
            if use_backup:
                data = win32cred.CredRead("XM5 Connect/LAN/" + self.pin, win32cred.CRED_TYPE_GENERIC)
                value = data["CredentialBlob"]
                if isinstance(value, bytes):
                    value = value.decode("utf-16-le")
                blob = base64.b64decode(value, validate=True)
            else:
                blob = base64.b64decode(self.prefs.value("phoneCredential", ""), validate=True)
            token = win32crypt.CryptUnprotectData(blob, None, None, None, 1)[1].decode("ascii")
            if len(token) == 64 and all(c in "0123456789abcdef" for c in token):
                return token
        except ImportError as error:
            self.connection_log("vault-unavailable", error)
        except (ValueError, pywintypes.error, TypeError):
            pass
        return None

    def remember(self, token, pin, host):
        if self.stored_token() != token:
            self.save_token(token)
        self.pin, self.host = pin, host
        self.prefs.setValue("phonePin", pin)
        self.prefs.setValue("phoneHost", host)
        self.prefs.sync()
        if self.stored_token(True) != token:
            try:
                win32cred.CredWrite(dict(Type=win32cred.CRED_TYPE_GENERIC,
                    TargetName="XM5 Connect/LAN/" + pin, UserName="XM5 Connect",
                    CredentialBlob=self.prefs.value("phoneCredential"),
                    Persist=win32cred.CRED_PERSIST_LOCAL_MACHINE), 0)
            except (ImportError, pywintypes.error, TypeError, ValueError):
                self.emit("notice", "Windows 凭据备份不可用，仍保留本机加密配对")

    def connection_log(self, stage, error=None):
        # Keep local diagnostics bounded and free of addresses, tokens and messages.
        try:
            path = Path(self.prefs.fileName()).with_name("connection.log")
            mode = "w" if path.exists() and path.stat().st_size > 32768 else "a"
            detail = ""
            if error is not None:
                frames = traceback.extract_tb(error.__traceback__)[-4:]
                detail = " " + type(error).__name__ + " " + " ".join(
                    f"{Path(frame.filename).name}:{frame.lineno}" for frame in frames)
            with path.open(mode, encoding="utf8") as stream:
                stream.write(time.strftime("%m-%d %H:%M:%S ") + stage + detail + "\n")
        except (OSError, RuntimeError):
            pass

    def supervise(self):
        while not self.stop.is_set():
            try:
                self.run()
                return
            except Exception as error:
                self.connection_log("restart", error)
                self.emit("notice", "正在恢复手机协同")
                self.stop.wait(3)

    def start(self):
        self.thread = threading.Thread(target=self.supervise, daemon=True, name="xm5-companion")
        self.thread.start()

    def add_service(self, zc, service, name):
        info = zc.get_service_info(service, name, timeout=1400)
        if info:
            for host in info.parsed_addresses(IPVersion.V4Only):
                if local_ip(host):
                    self.candidates[name] = host
                    self.emit("found", host)
                    self.wake.set()

    update_service = add_service

    def remove_service(self, zc, service, name):
        self.candidates.pop(name, None)

    def invite(self, host):
        if not local_ip(host):
            self.emit("notice", "请输入手机的局域网 IPv4 地址")
            return
        self.cancel_qr()
        self.host = host
        self.repair = self.authorization_lost
        self.authorization_lost = False
        self.pairing = self.repair or not self.pin
        self.wake.set()

    def cancel_qr(self):
        self.qr_cancel.set()

    def qr(self, host):
        self.cancel_qr()
        cancel = self.qr_cancel = threading.Event()
        def listen():
            with socket.socket(socket.AF_INET, socket.SOCK_DGRAM) as udp:
                try:
                    udp.bind((host, 0))
                    udp.settimeout(.5)
                    nonce = secrets.token_hex(16)
                    self.emit("qr", f"xm5://{host}:{udp.getsockname()[1]}/{nonce}")
                    deadline = time.monotonic() + 90
                    while not cancel.is_set() and time.monotonic() < deadline:
                        try:
                            data, peer = udp.recvfrom(128)
                        except TimeoutError:
                            continue
                        if data == nonce.encode() and local_ip(peer[0]) and not cancel.is_set():
                            self.emit("scan", peer[0])
                            return
                    if not cancel.is_set():
                        self.emit("notice", "二维码已过期")
                except OSError as error:
                    self.emit("notice", str(error))
        threading.Thread(target=listen, name="xm5-qr", daemon=True).start()

    def send(self, op, **fields):
        ws = self.ws
        if ws is None or not self.online:
            return False
        try:
            ws.send(json.dumps(dict(op=op, **fields)))
            return True
        except (WebSocketException, OSError) as error:
            self.emit("notice", str(error))
            return False

    def confirm(self):
        if self.ws and self.pairing:
            try:
                self.accepted = True
                self.ws.send('{"op":"confirm"}')
            except (WebSocketException, OSError) as error:
                self.emit("notice", str(error))

    def forget(self):
        self.send("forget")
        if self.pin:
            try:
                win32cred.CredDelete("XM5 Connect/LAN/" + self.pin, win32cred.CRED_TYPE_GENERIC)
            except (ImportError, pywintypes.error):
                pass
        self.pin = ""
        self.authorization_lost = False
        for k in ("phonePin", "phoneCredential", "phoneHost"):
            self.prefs.remove(k)
        self.prefs.sync()
        self.cancel()

    def cancel(self):
        if self.repair:
            self.authorization_lost = True
        self.repair = False
        self.cancel_qr()
        self.pairing = False
        if self.ws:
            self.ws.close()
        self.wake.set()

    def close(self):
        self.stop.set()
        self.cancel()
        if self.thread:
            self.thread.join(timeout=5)

    def run(self):
        self.connection_log("resume" if self.pin else "unpaired")
        self.zc = self.browser = None
        try:
            try:
                self.zc = Zeroconf(ip_version=IPVersion.V4Only)
                self.browser = ServiceBrowser(self.zc, SERVICE, self)
            except Exception as error:
                # Discovery is optional. Always try the last verified host even
                # if mDNS initialization fails in the packaged application.
                self.connection_log("discovery", error)
                self.emit("notice", "自动发现暂不可用，可手填手机地址")
            attempts = 0
            while not self.stop.is_set():
                self.wake.clear()
                if (self.pin or self.pairing) and not self.authorization_lost:
                    discovered = list(self.candidates.copy().values()) if self.pin else []
                    hosts = [self.host] if self.pairing else [self.host, *discovered]
                    if attempts and not self.pairing:
                        hosts = [*discovered, self.host]
                    for host in dict.fromkeys(hosts):
                        if self.stop.is_set() or self.authorization_lost or not (self.pin or self.pairing):
                            break
                        try:
                            if local_ip(host):
                                try:
                                    self.session(host)
                                except ConnectionClosed as closed:
                                    if not (closed.rcvd and closed.rcvd.reason == "Forget the previous computer first"):
                                        raise
                                    backup = self.stored_token(True) if self.pin else None
                                    if not backup or backup == self.stored_token():
                                        raise
                                    self.session(host, backup)
                        except (OSError, WebSocketException, ValueError) as error:
                            if not self.stop.is_set() and (self.online or attempts in (0, 3)):
                                self.connection_log("offline" if self.online else "connection", error)
                            reason = error.rcvd.reason if isinstance(error, ConnectionClosed) and error.rcvd else ""
                            if reason == "Forget the previous computer first" or self.repair:
                                self.host = host
                                self.authorization_lost = True
                                self.connection_log("authorization")
                                self.emit("reauthorize", "")
                                break
                            if not self.stop.is_set() and (self.pin or self.pairing):
                                self.emit("notice", "正在等待手机重新连接" if self.pin else "未能连接，请检查手机协同和局域网")
                            if self.online:
                                break
                        finally:
                            if self.online:
                                attempts = 0
                            self.repair = False
                            self.pairing = False
                            self.online = False
                            self.ws = None
                            self.remote.disconnect()
                            self.emit("offline", "")
                self.wake.wait((.2, .45, .85, 1.5, 3.0)[min(attempts, 4)] if self.pin else 4)
                attempts += 1
        finally:
            if self.browser:
                self.browser.cancel()
            if self.zc:
                self.zc.close()

    def session(self, host, backup=None):
        # Self-signed Android Keystore identity. Never send the saved token until
        # the certificate matches the identity both people confirmed on first use.
        tls = ssl.SSLContext(ssl.PROTOCOL_TLS_CLIENT)
        tls.check_hostname = False
        tls.verify_mode = ssl.CERT_NONE
        with connect(f"wss://{host}:18556/xm5", ssl=tls, proxy=None, compression=None,
                     open_timeout=2 if self.pin and not self.pairing else 4,
                     close_timeout=.45, ping_interval=3, ping_timeout=4,
                     max_size=16384) as ws:
            cert = ws.socket.getpeercert(binary_form=True)
            pin = hashlib.sha256(cert).hexdigest()
            if self.pin and pin != self.pin:
                raise ValueError("手机身份不匹配，未发送凭据")
            token = backup or (self.stored_token() or self.stored_token(True) if self.pin else None)
            if not token and self.pin and not self.repair:
                self.authorization_lost = True
                self.connection_log("no-credential")
                self.emit("reauthorize", "")
                return
            token = token or secrets.token_hex(32)
            if (not self.pin and not self.pairing) or self.stop.is_set():
                return
            self.accepted = False
            self.ws = ws
            ws.send(json.dumps({"op":"hello", "token":token, "repair":self.repair}))
            confirmed = bool(self.pin)
            while not self.stop.is_set():
                # A stalled hello must not wait for the phone's long pairing timeout.
                msg = json.loads(ws.recv(timeout=None if self.online or self.pairing else 5))
                if not isinstance(msg, dict):
                    raise ValueError("无效消息")
                op = msg.get("op")
                if op == "confirm":
                    if not self.pairing:
                        self.host = host
                        self.authorization_lost = True
                        self.emit("reauthorize", "")
                        return
                    confirmed = False
                    code = hashlib.sha256(cert + token.encode()).hexdigest()[:12].upper()
                    self.emit("confirm", " ".join(code[i:i+4] for i in range(0,12,4)))
                elif op == "ready" and not self.online:
                    if not confirmed and not self.accepted:
                        raise ValueError("电脑端尚未确认")
                    self.remember(token, pin, host)
                    self.repair = False
                    self.authorization_lost = False
                    self.checks_enabled = msg.get("stateChecks") is True
                    self.online = True
                    self.pairing = False
                    self.connection_log("authorized")
                    self.emit("ready", (ws, host))
                elif not self.online:
                    raise ValueError("未授权的配对消息")
                elif op == "forgotten":
                    self.forget()
                    return
                elif op in ("idle", "release", "take", "restore", "mismatch"):
                    # Clear in receive order, before any frames from the new owner arrive.
                    self.remote.disconnect()
                    self.emit(op, (ws, msg))
                elif op == "done":
                    self.remote.finished(msg)
                elif op == "frame":
                    self.remote.receive(decode_packet(msg), snapshot=msg.get("snapshot") is True)
                elif op in ("stateResult", "probe", "snapshot", "phone", "command", "qualityChanging"):
                    self.emit(op, (ws, msg))
                elif op in {"error", "mediaState", "mediaCommand",
                            "eqEntry", "eqReady", "historyReady5", "history5", "music5", "coverNeed", "coverData", "announce", "scenesBegin", "scene", "scenesEnd"}:
                    self.emit(op, msg)
