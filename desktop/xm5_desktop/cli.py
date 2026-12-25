"""Command-line interface for XM5 Connect Windows Desktop Companion."""

from __future__ import annotations

import argparse
import json
import sys
import time
import urllib.error
import urllib.request
import webbrowser
from typing import Any, Dict, List, Optional

from .bt_client import CompanionController
from .hotkeys import GlobalHotkeyManager
from .sync_protocol import ControlHolder
from .tray import DEFAULT_HOTKEY_HINTS, SystemTrayManager
from .v2_protocol import AmbientSoundMode
from .web_dashboard import DashboardServer


def _api_request(base_url: str, path: str, payload: Optional[Dict[str, Any]] = None) -> Dict[str, Any]:
    url = base_url.rstrip("/") + path
    if payload is None:
        req = urllib.request.Request(url, method="GET")
    else:
        body = json.dumps(payload).encode("utf-8")
        req = urllib.request.Request(
            url,
            data=body,
            headers={"Content-Type": "application/json"},
            method="POST",
        )
    with urllib.request.urlopen(req, timeout=3.0) as resp:
        return json.loads(resp.read().decode("utf-8"))


def _serve(args: argparse.Namespace) -> int:
    demo = args.demo or not bool(args.bt_mac)
    controller = CompanionController(
        demo_mode=demo,
        bt_mac=args.bt_mac,
        bt_channel=args.bt_channel,
    )
    if args.bt_mac and not demo:
        ok, msg = controller.request_control_handoff(ControlHolder.PC, reason="cli")
        print(f"[BT] {msg}" + ("" if ok else " (you can still control via LAN WebSocket)"))

    if args.ws:
        print(f"[WS] Connecting to Android LAN server: {args.ws}")
        controller.connect_ws(args.ws)

    server = DashboardServer(controller, host=args.host, port=args.port)
    server.start()
    url = server.url

    hk_mgr: Optional[GlobalHotkeyManager] = None
    if getattr(args, "hotkeys", False):
        hk_mgr = GlobalHotkeyManager(controller)
        controller.attach_hotkey_manager(hk_mgr)
        if hk_mgr.start():
            st = hk_mgr.status_dict()
            print(f"[Hotkeys] Registered {st['registeredCount']}/{st['totalBindings']} Win32 global hotkeys.")
        else:
            st = hk_mgr.status_dict()
            print(f"[Hotkeys] Could not register global hotkeys: {st['lastError'] or 'unavailable'}")

    tray: Optional[SystemTrayManager] = None
    if args.tray:
        tray = SystemTrayManager(controller, dashboard_url=url)
        if tray.start():
            print("[Tray] Windows system tray icon started.")
        else:
            print("[Tray] Optional 'pystray'/'Pillow' not installed; skipping tray icon.")

    print("=" * 60)
    print(f" XM5 Connect — Windows Desktop Companion")
    print(f" Dashboard : {url}")
    print(f" Mode      : {'Demo WH-1000XM5 Simulator' if demo else f'Real RFCOMM ({args.bt_mac})'}")
    print(f" LAN Sync  : {args.ws or 'Not connected (enter ws://<phone-ip>:18556 in Dashboard)'}")
    print(f" Hotkeys   : {'ACTIVE (Win32 RegisterHotKey)' if (hk_mgr and hk_mgr.is_active) else 'Disabled (pass --hotkeys to enable)'}")
    for hk, desc in DEFAULT_HOTKEY_HINTS.items():
        print(f"   - {hk:<12} {desc}")
    print(" Press Ctrl+C to stop.")
    print("=" * 60)

    if not args.no_browser:
        try:
            webbrowser.open(url)
        except Exception:
            pass

    try:
        while True:
            time.sleep(0.5)
    except KeyboardInterrupt:
        print("\nShutting down XM5 Connect Desktop Companion...")
    finally:
        if hk_mgr is not None:
            hk_mgr.stop()
        if tray is not None:
            tray.stop()
        server.stop()
        controller.shutdown()
    return 0


def _print_status(snapshot: Dict[str, Any]) -> None:
    hp = snapshot["headphone"]
    ws = snapshot["wsSync"]
    print(f"Device        : {hp.get('deviceName')} (fw {hp.get('firmwareVersion')})")
    print(f"Connection    : {hp.get('connectionState')} [{hp.get('backendMode')}]")
    print(f"Battery       : {hp.get('batteryLevel')}% {'(Charging)' if hp.get('isCharging') else ''}")
    print(f"Codec         : {hp.get('codec')}")
    print(
        f"Ambient Mode  : {hp.get('ambientSoundMode')} "
        f"(level={hp.get('ambientSoundLevel')}, focusOnVoice={hp.get('focusOnVoice')})"
    )
    print(f"Equalizer     : {hp.get('eqPreset')} bands={hp.get('eqBands')} ClearBass={hp.get('clearBass')}")
    print(f"DSEE Extreme  : {'ON' if hp.get('dseeExtreme') else 'OFF'}")
    print(f"Speak-to-Chat : {'ON' if hp.get('speakToChatEnabled') else 'OFF'}")
    print(f"Conn Quality  : {hp.get('connectionQualityMode')}")
    print(f"Control Holder: {snapshot.get('controlHolder')}")
    print(f"LAN WebSocket : {'CONNECTED ' + ws.get('url', '') if ws.get('connected') else 'DISCONNECTED'}")


def _quick_action(args: argparse.Namespace, action: str) -> int:
    # Try talking to a running dashboard first; fall back to local demo controller when --demo is passed.
    try:
        if action == "status":
            snap = _api_request(args.api, "/api/state")
            _print_status(snap)
            return 0
        if action == "nc":
            res = _api_request(args.api, "/api/ambient", {"mode": "NOISE_CANCELING", "level": 12, "focusOnVoice": False})
            print(f"[OK] {res.get('message', 'Noise Canceling enabled')}")
            return 0
        if action == "amb":
            res = _api_request(
                args.api,
                "/api/ambient",
                {"mode": "AMBIENT_SOUND", "level": args.level, "focusOnVoice": bool(args.voice)},
            )
            print(f"[OK] {res.get('message', f'Ambient Sound level {args.level} enabled')}")
            return 0
        if action == "off":
            res = _api_request(args.api, "/api/ambient", {"mode": "OFF", "level": 12, "focusOnVoice": False})
            print(f"[OK] {res.get('message', 'Ambient Sound Control Off')}")
            return 0
        if action == "handoff":
            res = _api_request(args.api, "/api/handoff", {"target": args.target.upper()})
            print(f"[OK] {res.get('message', 'Control handoff requested')}")
            return 0
    except urllib.error.URLError:
        if not getattr(args, "demo", False):
            print(
                f"[Error] No running XM5 Connect dashboard at {args.api}. "
                "Start it with `python run_desktop.py serve --demo` or pass `--demo`.",
                file=sys.stderr,
            )
            return 1

    # Local one-shot fallback in demo mode
    ctrl = CompanionController(demo_mode=True)
    try:
        if action == "nc":
            ctrl.set_ambient_sound(AmbientSoundMode.NOISE_CANCELING, 12, False)
        elif action == "amb":
            ctrl.set_ambient_sound(AmbientSoundMode.AMBIENT_SOUND, args.level, bool(args.voice))
        elif action == "off":
            ctrl.set_ambient_sound(AmbientSoundMode.OFF, 12, False)
        elif action == "handoff":
            target = ControlHolder.PC if args.target.lower() == "pc" else ControlHolder.PHONE
            ctrl.request_control_handoff(target)
        _print_status(ctrl.get_dashboard_snapshot())
        return 0
    finally:
        ctrl.shutdown()


def build_parser() -> argparse.ArgumentParser:
    parser = argparse.ArgumentParser(
        prog="xm5-desktop",
        description="XM5 Connect — Windows Desktop Companion for Sony WH-1000XM5",
    )
    sub = parser.add_subparsers(dest="command")

    # serve
    p_serve = sub.add_parser("serve", help="Run the local dark Web Dashboard & companion daemon")
    p_serve.add_argument("--demo", action="store_true", help="Run with built-in virtual WH-1000XM5 simulator")
    p_serve.add_argument("--bt-mac", type=str, default=None, help="WH-1000XM5 Bluetooth MAC for direct RFCOMM")
    p_serve.add_argument("--bt-channel", type=int, choices=range(1, 31), help="Override automatically detected Sony RFCOMM channel")
    p_serve.add_argument("--ws", type=str, default=None, help="Android LAN WebSocket URL (ws://<phone-ip>:18556)")
    p_serve.add_argument("--host", type=str, default="127.0.0.1", help="Dashboard bind host (default: 127.0.0.1)")
    p_serve.add_argument("--port", type=int, default=18555, help="Dashboard HTTP port (default: 18555)")
    p_serve.add_argument("--tray", action="store_true", help="Enable optional Windows system tray icon")
    p_serve.add_argument("--hotkeys", action="store_true", help="Register Win32 global hotkeys (Ctrl+Alt+N/A/O/H)")
    p_serve.add_argument("--no-browser", action="store_true", help="Do not auto-open the web browser")

    # connect (convenience alias for serve --ws)
    p_conn = sub.add_parser("connect", help="Connect to Android XM5 Connect LAN WebSocket server and open dashboard")
    p_conn.add_argument("--ws", type=str, required=True, help="Android LAN WebSocket URL (ws://<phone-ip>:18556)")
    p_conn.add_argument("--host", type=str, default="127.0.0.1")
    p_conn.add_argument("--port", type=int, default=18555)
    p_conn.add_argument("--tray", action="store_true")
    p_conn.add_argument("--hotkeys", action="store_true", help="Register Win32 global hotkeys (Ctrl+Alt+N/A/O/H)")
    p_conn.add_argument("--no-browser", action="store_true")

    # status / nc / amb / off / handoff
    for name, help_text in (
        ("status", "Show current WH-1000XM5 status"),
        ("nc", "Switch headphones to Noise Canceling"),
        ("off", "Turn Ambient Sound Control Off"),
    ):
        p = sub.add_parser(name, help=help_text)
        p.add_argument("--api", type=str, default="http://127.0.0.1:18555")
        p.add_argument("--demo", action="store_true", help="Fallback to one-shot demo state if daemon is not running")

    p_amb = sub.add_parser("amb", help="Switch headphones to Ambient Sound with level 1..20")
    p_amb.add_argument("level", type=int, nargs="?", default=12, help="Ambient Sound level (1..20, default: 12)")
    p_amb.add_argument("--voice", action="store_true", help="Enable Focus on Voice")
    p_amb.add_argument("--api", type=str, default="http://127.0.0.1:18555")
    p_amb.add_argument("--demo", action="store_true")

    p_ho = sub.add_parser("handoff", help="Request RFCOMM control handoff between PC and Phone")
    p_ho.add_argument("target", choices=["pc", "phone"], help="Target control holder")
    p_ho.add_argument("--api", type=str, default="http://127.0.0.1:18555")
    p_ho.add_argument("--demo", action="store_true")

    return parser


def main(argv: Optional[List[str]] = None) -> int:
    parser = build_parser()
    args = parser.parse_args(argv)
    if not args.command:
        parser.print_help()
        return 0

    if args.command == "serve":
        return _serve(args)
    if args.command == "connect":
        args.demo = True
        args.bt_mac = None
        args.bt_channel = None
        return _serve(args)
    if args.command in ("status", "nc", "amb", "off", "handoff"):
        return _quick_action(args, args.command)
    return 1
