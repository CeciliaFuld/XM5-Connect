"""Zero-dependency Sound Connect–styled dark Web Dashboard (`127.0.0.1:18555`).

Uses Python stdlib `http.server.ThreadingHTTPServer` and exposes a clean JSON
REST API + responsive single-page dark UI (`#121212` / `#232325` / `#4C8DF6`).
"""

from __future__ import annotations

import json
import threading
from http import HTTPStatus
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
from typing import Any, Dict, Optional, Tuple
from urllib.parse import urlparse

from .bt_client import CompanionController
from .sync_protocol import ControlHolder
from .v2_protocol import (
    AmbientSoundMode,
    ConnectionQualityMode,
    EqPreset,
    SpeakToChatDuration,
    SpeakToChatSensitivity,
)


DASHBOARD_HTML = r"""<!DOCTYPE html>
<html lang="zh-CN">
<head>
<meta charset="UTF-8" />
<meta name="viewport" content="width=device-width, initial-scale=1.0" />
<title>XM5 Connect · Windows Desktop Companion</title>
<style>
  :root {
    --bg: #121212;
    --card: #232325;
    --card-elev: #2D2D31;
    --border: #34343A;
    --sony-blue: #4C8DF6;
    --sony-blue-glow: rgba(76, 141, 246, 0.22);
    --text: #F2F2F5;
    --muted: #9D9DA6;
    --green: #38C976;
    --amber: #F5A623;
    --red: #F25F5C;
  }
  * { box-sizing: border-box; margin: 0; padding: 0; }
  body {
    background: var(--bg);
    color: var(--text);
    font-family: "Segoe UI", "Microsoft YaHei UI", system-ui, -apple-system, sans-serif;
    line-height: 1.45;
    min-height: 100vh;
  }
  .layout {
    display: grid;
    grid-template-columns: 220px 1fr;
    min-height: 100vh;
  }
  .sidebar {
    background: #18181A;
    border-right: 1px solid var(--border);
    padding: 20px 14px;
    display: flex;
    flex-direction: column;
    gap: 8px;
  }
  .brand {
    display: flex;
    align-items: center;
    gap: 10px;
    padding: 6px 10px 18px;
    border-bottom: 1px solid var(--border);
    margin-bottom: 8px;
  }
  .brand-dot {
    width: 34px; height: 34px; border-radius: 10px;
    background: linear-gradient(135deg, var(--sony-blue), #2B5EC7);
    display: grid; place-items: center; font-weight: 700; font-size: 14px;
  }
  .brand h1 { font-size: 15px; font-weight: 700; }
  .brand small { display: block; font-size: 11px; color: var(--muted); }
  .nav-btn {
    background: transparent; border: none; color: var(--muted);
    text-align: left; padding: 10px 12px; border-radius: 12px;
    font-size: 13px; cursor: pointer; transition: 0.15s;
  }
  .nav-btn:hover { background: var(--card); color: var(--text); }
  .nav-btn.active { background: var(--sony-blue-glow); color: var(--sony-blue); font-weight: 600; }
  .sidebar-footer {
    margin-top: auto;
    padding: 12px;
    background: var(--card);
    border-radius: 14px;
    font-size: 12px;
    color: var(--muted);
  }
  .main {
    padding: 22px 26px 40px;
    max-width: 1260px;
    width: 100%;
    margin: 0 auto;
  }
  .hero {
    background: linear-gradient(145deg, #232325 0%, #1B1C22 100%);
    border: 1px solid var(--border);
    border-radius: 22px;
    padding: 20px 24px;
    display: flex;
    align-items: center;
    justify-content: space-between;
    gap: 20px;
    margin-bottom: 18px;
    flex-wrap: wrap;
  }
  .hero-left { display: flex; align-items: center; gap: 18px; }
  .xm5-svg { width: 68px; height: 68px; flex-shrink: 0; }
  .hero-title { font-size: 22px; font-weight: 700; letter-spacing: 0.2px; }
  .pill-row { display: flex; flex-wrap: wrap; gap: 8px; margin-top: 8px; }
  .pill {
    display: inline-flex; align-items: center; gap: 6px;
    background: var(--card-elev); border: 1px solid var(--border);
    padding: 4px 10px; border-radius: 999px; font-size: 12px; color: var(--text);
  }
  .pill.blue { background: var(--sony-blue-glow); border-color: var(--sony-blue); color: #8AB6FF; font-weight: 600; }
  .pill.green { background: rgba(56, 201, 118, 0.15); border-color: rgba(56, 201, 118, 0.45); color: var(--green); }
  .pill.amber { background: rgba(245, 166, 35, 0.16); border-color: rgba(245, 166, 35, 0.45); color: var(--amber); }
  .hero-actions { display: flex; align-items: center; gap: 10px; flex-wrap: wrap; }

  .grid {
    display: grid;
    grid-template-columns: repeat(auto-fit, minmax(350px, 1fr));
    gap: 16px;
  }
  .card {
    background: var(--card);
    border: 1px solid var(--border);
    border-radius: 20px;
    padding: 18px 20px;
  }
  .card.full { grid-column: 1 / -1; }
  .card-header {
    display: flex; align-items: center; justify-content: space-between;
    margin-bottom: 14px; gap: 10px;
  }
  .card-title { font-size: 15px; font-weight: 600; }
  .card-sub { font-size: 12px; color: var(--muted); }

  .circle-group {
    display: grid; grid-template-columns: repeat(3, 1fr); gap: 12px; margin-bottom: 14px;
  }
  .circle-group.two { grid-template-columns: repeat(2, 1fr); }
  .circle-btn {
    background: var(--card-elev); border: 1px solid var(--border);
    border-radius: 16px; padding: 14px 10px; color: var(--text);
    cursor: pointer; display: flex; flex-direction: column; align-items: center; gap: 6px;
    transition: 0.16s; font-size: 13px;
  }
  .circle-btn:hover { border-color: var(--sony-blue); }
  .circle-btn.active {
    background: var(--sony-blue); border-color: var(--sony-blue); color: #fff; font-weight: 600;
    box-shadow: 0 6px 18px rgba(76, 141, 246, 0.35);
  }
  .btn {
    background: var(--card-elev); border: 1px solid var(--border); color: var(--text);
    padding: 8px 14px; border-radius: 12px; font-size: 13px; cursor: pointer; transition: 0.15s;
  }
  .btn:hover { border-color: var(--sony-blue); }
  .btn.primary { background: var(--sony-blue); border-color: var(--sony-blue); color: #fff; font-weight: 600; }
  .btn.danger { background: rgba(242, 95, 92, 0.16); border-color: rgba(242, 95, 92, 0.5); color: #FF8C8A; }
  .btn.sm { padding: 5px 10px; font-size: 12px; border-radius: 10px; }

  .row { display: flex; align-items: center; justify-content: space-between; gap: 12px; margin: 10px 0; }
  .input {
    background: #171719; border: 1px solid var(--border); color: var(--text);
    padding: 8px 12px; border-radius: 10px; font-size: 13px; width: 100%;
  }
  .input:focus { outline: none; border-color: var(--sony-blue); }
  input[type="range"] { width: 100%; accent-color: var(--sony-blue); cursor: pointer; }
  select.input { width: auto; min-width: 140px; }

  .switch { position: relative; display: inline-block; width: 44px; height: 24px; flex-shrink: 0; }
  .switch input { opacity: 0; width: 0; height: 0; }
  .slider {
    position: absolute; cursor: pointer; inset: 0;
    background: #3B3B42; border-radius: 24px; transition: 0.2s;
  }
  .slider:before {
    content: ""; position: absolute; height: 18px; width: 18px; left: 3px; bottom: 3px;
    background: #fff; border-radius: 50%; transition: 0.2s;
  }
  .switch input:checked + .slider { background: var(--sony-blue); }
  .switch input:checked + .slider:before { transform: translateX(20px); }

  .eq-grid {
    display: grid; grid-template-columns: repeat(6, 1fr); gap: 8px; margin-top: 10px;
  }
  .eq-col {
    background: var(--card-elev); border-radius: 12px; padding: 10px 6px;
    display: flex; flex-direction: column; align-items: center; gap: 6px; font-size: 11px;
  }
  .eq-col input[type="range"] { width: 100%; }
  .eq-val { color: var(--sony-blue); font-weight: 700; font-size: 12px; }

  .preset-wrap { display: flex; flex-wrap: wrap; gap: 6px; margin-bottom: 10px; }
  .chip {
    background: var(--card-elev); border: 1px solid var(--border); color: var(--muted);
    padding: 4px 10px; border-radius: 999px; font-size: 12px; cursor: pointer;
  }
  .chip.active { background: var(--sony-blue); border-color: var(--sony-blue); color: #fff; font-weight: 600; }

  .log-box {
    background: #141416; border: 1px solid var(--border); border-radius: 14px;
    max-height: 260px; overflow-y: auto; font-family: "Cascadia Code", Consolas, monospace;
    font-size: 12px; padding: 8px;
  }
  .log-item { padding: 6px 8px; border-bottom: 1px solid #222227; display: flex; gap: 8px; align-items: baseline; }
  .log-item:last-child { border-bottom: none; }
  .tag { padding: 1px 6px; border-radius: 6px; font-weight: 700; font-size: 11px; flex-shrink: 0; }
  .tag.TX { background: rgba(76,141,246,0.2); color: #7FB2FF; }
  .tag.RX { background: rgba(56,201,118,0.2); color: #5CE092; }
  .tag.BLOCKED { background: rgba(242,95,92,0.25); color: #FF7B78; }
  .tag.INFO { background: rgba(157,157,166,0.2); color: #C7C7D1; }
  .tag.ERROR { background: rgba(245,166,35,0.22); color: #F5B84B; }

  .notif-list { max-height: 220px; overflow-y: auto; display: flex; flex-direction: column; gap: 8px; }
  .notif-item {
    background: var(--card-elev); border-radius: 12px; padding: 10px 12px;
    border-left: 3px solid var(--sony-blue);
  }
  .toast {
    position: fixed; right: 20px; bottom: 20px;
    background: #1E2430; border: 1px solid var(--sony-blue); color: var(--text);
    padding: 10px 16px; border-radius: 12px; font-size: 13px;
    box-shadow: 0 8px 24px rgba(0,0,0,0.45); display: none; z-index: 99;
  }
  @media (max-width: 820px) {
    .layout { grid-template-columns: 1fr; }
    .sidebar { flex-direction: row; overflow-x: auto; border-right: none; border-bottom: 1px solid var(--border); }
    .sidebar-footer { display: none; }
  }
</style>
</head>
<body>
<div class="layout">
  <aside class="sidebar">
    <div class="brand">
      <div class="brand-dot">XM5</div>
      <div>
        <h1>XM5 Connect</h1>
        <small>Windows Companion</small>
      </div>
    </div>
    <button class="nav-btn active" onclick="scrollToEl('sec-device', this)">🎧 我的设备</button>
    <button class="nav-btn" onclick="scrollToEl('sec-eq', this)">🎚️ 均衡器与音质</button>
    <button class="nav-btn" onclick="scrollToEl('sec-sync', this)">📡 双端互联与控制权</button>
    <button class="nav-btn" onclick="scrollToEl('sec-voice', this)">🔊 通知语音播报</button>
    <button class="nav-btn" onclick="scrollToEl('sec-logs', this)">🛡️ 协议日志与白名单</button>
    <div class="sidebar-footer">
      <div style="display:flex;align-items:center;justify-content:space-between;gap:6px;">
        <strong>全局快捷键</strong>
        <span class="pill" id="hk-badge" style="padding:2px 8px;font-size:11px;">未启用</span>
      </div>
      <div id="hk-list" style="margin-top:8px;">
        <div>Ctrl+Alt+N · 降噪</div>
        <div>Ctrl+Alt+A · 环境声音</div>
        <div>Ctrl+Alt+O · 关闭</div>
        <div>Ctrl+Alt+H · 切控制权</div>
      </div>
      <div id="hk-last" style="margin-top:6px;font-size:11px;color:var(--sony-blue);"></div>
    </div>
  </aside>

  <main class="main">
    <section id="sec-device" class="hero">
      <div class="hero-left">
        <svg class="xm5-svg" viewBox="0 0 64 64" fill="none">
          <rect width="64" height="64" rx="18" fill="#2B2B30"/>
          <path d="M16 34C16 22 23 15 32 15C41 15 48 22 48 34" stroke="#E8E8EE" stroke-width="4.5" stroke-linecap="round"/>
          <rect x="11" y="30" width="11" height="20" rx="5.5" fill="#4C8DF6"/>
          <rect x="42" y="30" width="11" height="20" rx="5.5" fill="#4C8DF6"/>
        </svg>
        <div>
          <div class="hero-title" id="hp-name">WH-1000XM5</div>
          <div class="pill-row">
            <span class="pill green" id="hp-conn">CONNECTED</span>
            <span class="pill" id="hp-bat">🔋 86%</span>
            <span class="pill blue" id="hp-codec">LDAC</span>
            <span class="pill" id="hp-mode-pill">降噪</span>
            <span class="pill amber" id="holder-pill">当前控制权：电脑端 (PC)</span>
            <span class="pill" id="hk-hero-pill">⌨️ 快捷键：未启用</span>
          </div>
        </div>
      </div>
      <div class="hero-actions">
        <button class="btn primary" id="handoff-hero-btn" onclick="toggleHandoff()">交还手机控制权</button>
        <button class="btn danger" onclick="powerOff()">⏻ 远程关机</button>
      </div>
    </section>

    <div class="grid">
      <!-- Ambient Sound Control -->
      <section class="card">
        <div class="card-header">
          <div>
            <div class="card-title">环境声音控制</div>
            <div class="card-sub">Sony V2 NC/ASM (0x68 0x17)</div>
          </div>
          <span class="pill" id="amb-level-badge">等级 12</span>
        </div>
        <div class="circle-group">
          <button class="circle-btn" id="btn-nc" onclick="setAmbient('NOISE_CANCELING')">🔇<span>降噪</span></button>
          <button class="circle-btn" id="btn-amb" onclick="setAmbient('AMBIENT_SOUND')">🌬️<span>环境声音</span></button>
          <button class="circle-btn" id="btn-off" onclick="setAmbient('OFF')">⭕<span>关闭</span></button>
        </div>
        <div class="row">
          <span class="card-sub">环境声等级 (1–20)</span>
          <span id="amb-slider-val" style="color:var(--sony-blue);font-weight:700;">12</span>
        </div>
        <input id="amb-slider" type="range" min="1" max="20" value="12" oninput="document.getElementById('amb-slider-val').textContent=this.value" onchange="setAmbient('AMBIENT_SOUND')" />
        <div class="row" style="margin-top:12px;">
          <div>
            <div style="font-size:13px;">关注语音 (Focus on Voice)</div>
            <div class="card-sub">仅允许人声穿透环境声音</div>
          </div>
          <label class="switch">
            <input type="checkbox" id="focus-voice" onchange="setAmbient(currentState.headphone.ambientSoundMode)" />
            <span class="slider"></span>
          </label>
        </div>
      </section>

      <!-- LAN Phone Sync & Control Handoff -->
      <section id="sec-sync" class="card">
        <div class="card-header">
          <div>
            <div class="card-title">双端局域网协同 (LAN WebSocket)</div>
            <div class="card-sub">单控制权仲裁 · 端口 18556</div>
          </div>
          <span class="pill" id="ws-badge">未连接手机</span>
        </div>
        <div class="row">
          <input class="input" id="ws-url" placeholder="ws://192.168.1.100:18556" value="ws://192.168.1.100:18556" />
        </div>
        <div class="row">
          <button class="btn primary" onclick="connectWs()">连接手机</button>
          <button class="btn" onclick="disconnectWs()">断开</button>
          <button class="btn" id="handoff-card-btn" onclick="toggleHandoff()">接管耳机控制权</button>
        </div>
        <div class="card-sub" id="ws-stats" style="margin-top:8px;">TX: 0 · RX: 0 · 支持 state_update / command / notification / control_handoff / session_sync</div>
      </section>

      <!-- Equalizer + Clear Bass + DSEE -->
      <section id="sec-eq" class="card full">
        <div class="card-header">
          <div>
            <div class="card-title">均衡器 (5 段 EQ + Clear Bass) & DSEE Extreme</div>
            <div class="card-sub">Sony V2 EQEBB (0x58 0x00)</div>
          </div>
          <div style="display:flex;align-items:center;gap:10px;">
            <span class="card-sub">DSEE Extreme</span>
            <label class="switch">
              <input type="checkbox" id="dsee-toggle" onchange="setDsee(this.checked)" />
              <span class="slider"></span>
            </label>
          </div>
        </div>
        <div class="preset-wrap" id="eq-presets"></div>
        <div class="eq-grid">
          <div class="eq-col"><span>Clear Bass</span><input type="range" min="-10" max="10" id="eq-cb" oninput="updateEqLabels()" onchange="sendCustomEq()"><span class="eq-val" id="val-cb">0</span></div>
          <div class="eq-col"><span>400 Hz</span><input type="range" min="-10" max="10" id="eq-b0" oninput="updateEqLabels()" onchange="sendCustomEq()"><span class="eq-val" id="val-b0">0</span></div>
          <div class="eq-col"><span>1 kHz</span><input type="range" min="-10" max="10" id="eq-b1" oninput="updateEqLabels()" onchange="sendCustomEq()"><span class="eq-val" id="val-b1">0</span></div>
          <div class="eq-col"><span>2.5 kHz</span><input type="range" min="-10" max="10" id="eq-b2" oninput="updateEqLabels()" onchange="sendCustomEq()"><span class="eq-val" id="val-b2">0</span></div>
          <div class="eq-col"><span>6.3 kHz</span><input type="range" min="-10" max="10" id="eq-b3" oninput="updateEqLabels()" onchange="sendCustomEq()"><span class="eq-val" id="val-b3">0</span></div>
          <div class="eq-col"><span>16 kHz</span><input type="range" min="-10" max="10" id="eq-b4" oninput="updateEqLabels()" onchange="sendCustomEq()"><span class="eq-val" id="val-b4">0</span></div>
        </div>
      </section>

      <!-- Speak-to-Chat -->
      <section class="card">
        <div class="card-header">
          <div>
            <div class="card-title">智能免摘 (Speak-to-Chat)</div>
            <div class="card-sub">开口说话自动切环境声并暂停音乐</div>
          </div>
          <label class="switch">
            <input type="checkbox" id="stc-toggle" onchange="sendSpeakToChat()" />
            <span class="slider"></span>
          </label>
        </div>
        <div class="row">
          <span class="card-sub">语音检测灵敏度</span>
          <select class="input" id="stc-sens" onchange="sendSpeakToChat()">
            <option value="AUTO">自动 (AUTO)</option>
            <option value="HIGH">高灵敏度 (HIGH)</option>
            <option value="LOW">低灵敏度 (LOW)</option>
          </select>
        </div>
        <div class="row">
          <span class="card-sub">对话结束恢复时间</span>
          <select class="input" id="stc-dur" onchange="sendSpeakToChat()">
            <option value="SHORT_5S">短 (5 秒)</option>
            <option value="STANDARD_15S">标准 (15 秒)</option>
            <option value="LONG_30S">长 (30 秒)</option>
            <option value="MANUAL">手动结束</option>
          </select>
        </div>
      </section>

      <!-- Connection Quality & Multipoint -->
      <section class="card">
        <div class="card-header">
          <div>
            <div class="card-title">Bluetooth 连接质量与双设备多点</div>
            <div class="card-sub">声音质量优先 (LDAC) vs 稳定连接优先</div>
          </div>
        </div>
        <div class="circle-group two">
          <button class="circle-btn" id="btn-cq-sq" onclick="setConnQuality('SOUND_QUALITY')">🎵<span>声音质量优先</span></button>
          <button class="circle-btn" id="btn-cq-st" onclick="setConnQuality('STABLE_CONNECTION')">📶<span>稳定连接优先</span></button>
        </div>
        <div id="mp-list"></div>
      </section>

      <!-- Forwarded Notification Feed & Windows TTS -->
      <section id="sec-voice" class="card full">
        <div class="card-header">
          <div>
            <div class="card-title">跨端消息转发与 Windows 语音播报 (TTS)</div>
            <div class="card-sub">手机推送消息 → 电脑端 System.Speech 朗读，避免多点切流延迟</div>
          </div>
          <div style="display:flex;align-items:center;gap:14px;">
            <label style="display:flex;align-items:center;gap:6px;font-size:12px;color:var(--muted);">
              Windows TTS
              <span class="switch"><input type="checkbox" id="tts-enabled" onchange="saveVoiceCfg()" /><span class="slider"></span></span>
            </label>
            <button class="btn sm primary" onclick="sendTestNotif()">测试播报</button>
          </div>
        </div>
        <div class="notif-list" id="notif-list">
          <div class="card-sub">暂无转发通知。连接 Android XM5 Connect 或点击“测试播报”体验 Windows 语音朗读。</div>
        </div>
      </section>

      <!-- Protocol Debug Log & Whitelist Safety -->
      <section id="sec-logs" class="card full">
        <div class="card-header">
          <div>
            <div class="card-title">V2 协议调试日志与 CommandWhitelist 安全拦截</div>
            <div class="card-sub">底层强制拦截 OTA (0x30..0x3F)、恢复出厂 (0xF8 0x09)、远程重启 (0x98 0x00 0x16) 与未知写入帧</div>
          </div>
          <div style="display:flex;gap:8px;">
            <button class="btn sm danger" onclick="testWhitelist()">测试白名单拦截</button>
            <button class="btn sm" onclick="clearLogs()">清空日志</button>
          </div>
        </div>
        <div class="log-box" id="log-box"></div>
      </section>
    </div>
  </main>
</div>
<div class="toast" id="toast"></div>

<script>
const EQ_PRESETS = ["OFF","BRIGHT","EXCITED","MELLOW","RELAXED","VOCAL","TREBLE_BOOST","BASS_BOOST","SPEECH","MANUAL","CUSTOM_1","CUSTOM_2"];
let currentState = null;

function toast(msg) {
  const el = document.getElementById("toast");
  el.textContent = msg;
  el.style.display = "block";
  clearTimeout(window._t);
  window._t = setTimeout(() => el.style.display = "none", 2800);
}

function scrollToEl(id, btn) {
  document.querySelectorAll(".nav-btn").forEach(b => b.classList.remove("active"));
  if (btn) btn.classList.add("active");
  const target = document.getElementById(id);
  if (target) target.scrollIntoView({ behavior: "smooth", block: "start" });
}

async function api(path, body) {
  const opts = body ? { method: "POST", headers: { "Content-Type": "application/json" }, body: JSON.stringify(body) } : { method: "GET" };
  const res = await fetch(path, opts);
  return await res.json();
}

function updateEqLabels() {
  document.getElementById("val-cb").textContent = document.getElementById("eq-cb").value;
  for (let i = 0; i < 5; i++) {
    document.getElementById("val-b" + i).textContent = document.getElementById("eq-b" + i).value;
  }
}

function render(snap) {
  currentState = snap;
  const hp = snap.headphone;
  const ws = snap.wsSync;
  const holder = snap.controlHolder;

  document.getElementById("hp-name").textContent = `${hp.deviceName} · v${hp.firmwareVersion}`;
  document.getElementById("hp-conn").textContent = `${hp.connectionState} (${hp.backendMode})`;
  document.getElementById("hp-bat").textContent = `🔋 ${hp.batteryLevel}%${hp.isCharging ? " ⚡" : ""}`;
  document.getElementById("hp-codec").textContent = hp.codec;
  const modeMap = { NOISE_CANCELING: "降噪", AMBIENT_SOUND: `环境声音 ${hp.ambientSoundLevel}`, OFF: "关闭" };
  document.getElementById("hp-mode-pill").textContent = modeMap[hp.ambientSoundMode] || hp.ambientSoundMode;
  document.getElementById("holder-pill").textContent = holder === "PC" ? "当前控制权：电脑端 (PC)" : "当前控制权：手机端 (Phone)";

  const handoffLabel = holder === "PC" ? "交还手机控制权" : "接管耳机控制权";
  document.getElementById("handoff-hero-btn").textContent = handoffLabel;
  document.getElementById("handoff-card-btn").textContent = handoffLabel;

  document.getElementById("btn-nc").classList.toggle("active", hp.ambientSoundMode === "NOISE_CANCELING");
  document.getElementById("btn-amb").classList.toggle("active", hp.ambientSoundMode === "AMBIENT_SOUND");
  document.getElementById("btn-off").classList.toggle("active", hp.ambientSoundMode === "OFF");
  document.getElementById("amb-slider").value = hp.ambientSoundLevel;
  document.getElementById("amb-slider-val").textContent = hp.ambientSoundLevel;
  document.getElementById("amb-level-badge").textContent = `等级 ${hp.ambientSoundLevel}`;
  document.getElementById("focus-voice").checked = !!hp.focusOnVoice;

  document.getElementById("dsee-toggle").checked = !!hp.dseeExtreme;
  const presetWrap = document.getElementById("eq-presets");
  presetWrap.innerHTML = EQ_PRESETS.map(p => `<button class="chip ${hp.eqPreset===p?'active':''}" onclick="setEqPreset('${p}')">${p}</button>`).join("");
  document.getElementById("eq-cb").value = hp.clearBass;
  (hp.eqBands || [0,0,0,0,0]).forEach((v, idx) => { const el = document.getElementById("eq-b" + idx); if (el) el.value = v; });
  updateEqLabels();

  document.getElementById("stc-toggle").checked = !!hp.speakToChatEnabled;
  document.getElementById("stc-sens").value = hp.speakToChatSensitivity || "AUTO";
  document.getElementById("stc-dur").value = hp.speakToChatDuration || "STANDARD_15S";

  document.getElementById("btn-cq-sq").classList.toggle("active", hp.connectionQualityMode === "SOUND_QUALITY");
  document.getElementById("btn-cq-st").classList.toggle("active", hp.connectionQualityMode === "STABLE_CONNECTION");

  const mpEl = document.getElementById("mp-list");
  const devs = hp.connectedDevices || [];
  mpEl.innerHTML = devs.map((d, idx) => `
    <div class="row" style="background:var(--card-elev);padding:8px 12px;border-radius:12px;">
      <div>
        <div style="font-size:13px;font-weight:600;">${idx+1}. ${d.name} ${d.isPlayingAudio ? "🔊" : ""}</div>
        <div class="card-sub">${d.macAddress}</div>
      </div>
      <button class="btn sm ${d.isPlayingAudio?'primary':''}" onclick="switchDevice('${d.macAddress}')">${d.isPlayingAudio?'正在播放':'切换至此'}</button>
    </div>`).join("");

  const wsBadge = document.getElementById("ws-badge");
  wsBadge.textContent = ws.connected ? "已连接手机" : "未连接手机";
  wsBadge.className = "pill " + (ws.connected ? "green" : "");
  document.getElementById("ws-stats").textContent = `TX: ${ws.messagesTx} · RX: ${ws.messagesRx} · 最近: ${ws.lastMessageType || "-"}${ws.lastError ? " · 错误: " + ws.lastError : ""}`;

  const hk = snap.hotkeys || { active: false, enabled: false, registeredCount: 0, totalBindings: 4, bindings: [] };
  const hkBadge = document.getElementById("hk-badge");
  const hkHero = document.getElementById("hk-hero-pill");
  if (hk.active) {
    hkBadge.textContent = `已激活 (${hk.registeredCount}/${hk.totalBindings})`;
    hkBadge.className = "pill green";
    hkHero.textContent = `⌨️ 全局快捷键已激活 (${hk.registeredCount}/${hk.totalBindings})`;
    hkHero.className = "pill green";
  } else if (hk.enabled) {
    hkBadge.textContent = "注册受限";
    hkBadge.className = "pill amber";
    hkHero.textContent = "⌨️ 快捷键未注册";
    hkHero.className = "pill amber";
  } else {
    hkBadge.textContent = "未启用";
    hkBadge.className = "pill";
    hkHero.textContent = "⌨️ 快捷键未启用 (--hotkeys)";
    hkHero.className = "pill";
  }
  const hkLast = document.getElementById("hk-last");
  hkLast.textContent = hk.lastTriggered ? `最近触发: ${hk.lastTriggered} (${hk.triggerCount})` : (hk.lastError || "");

  document.getElementById("tts-enabled").checked = !!snap.voiceNotify.ttsEnabled;
  const nEl = document.getElementById("notif-list");
  if (snap.notifications && snap.notifications.length) {
    nEl.innerHTML = snap.notifications.map(n => `
      <div class="notif-item">
        <div style="display:flex;justify-content:space-between;font-size:12px;">
          <strong>${n.app}${n.sender ? " · " + n.sender : ""}</strong>
          <span class="card-sub">${n.spoken ? "🔊 已播报" : "已记录"}</span>
        </div>
        <div style="font-size:13px;margin-top:4px;">${n.text}</div>
      </div>`).join("");
  }

  const logBox = document.getElementById("log-box");
  logBox.innerHTML = (snap.protocolLogs || []).map(l => `
    <div class="log-item">
      <span class="tag ${l.direction}">${l.direction}</span>
      <span style="color:#D8D8E0;min-width:165px;">${l.commandName}</span>
      <span style="color:var(--muted);flex:1;">${l.summary}${l.rawHex ? " [" + l.rawHex + "]" : ""}</span>
    </div>`).join("");
}

async function refresh() {
  try { render(await api("/api/state")); } catch (e) {}
}
async function setAmbient(mode) {
  const level = parseInt(document.getElementById("amb-slider").value, 10);
  const focusOnVoice = document.getElementById("focus-voice").checked;
  const r = await api("/api/ambient", { mode, level, focusOnVoice });
  toast(r.message || "已更新环境声音控制");
  refresh();
}
async function setEqPreset(preset) {
  const r = await api("/api/eq", { preset });
  toast(r.message || `EQ: ${preset}`);
  refresh();
}
async function sendCustomEq() {
  const clearBass = parseInt(document.getElementById("eq-cb").value, 10);
  const bands = [0,1,2,3,4].map(i => parseInt(document.getElementById("eq-b" + i).value, 10));
  const r = await api("/api/eq", { preset: "MANUAL", bands, clearBass });
  toast(r.message || "已更新自定义 EQ");
  refresh();
}
async function setDsee(enabled) {
  const r = await api("/api/dsee", { enabled });
  toast(r.message || "已切换 DSEE Extreme");
  refresh();
}
async function sendSpeakToChat() {
  const r = await api("/api/speak_to_chat", {
    enabled: document.getElementById("stc-toggle").checked,
    sensitivity: document.getElementById("stc-sens").value,
    duration: document.getElementById("stc-dur").value,
  });
  toast(r.message || "已更新智能免摘");
  refresh();
}
async function setConnQuality(mode) {
  const r = await api("/api/connection_quality", { mode });
  toast(r.message || "已更新连接质量");
  refresh();
}
async function switchDevice(macAddress) {
  const r = await api("/api/multipoint/switch", { macAddress });
  toast(r.message || "已切换音源");
  refresh();
}
async function connectWs() {
  const url = document.getElementById("ws-url").value.trim();
  const r = await api("/api/ws/connect", { url });
  toast(r.message || "正在连接手机 WebSocket");
  refresh();
}
async function disconnectWs() {
  const r = await api("/api/ws/disconnect", {});
  toast(r.message || "已断开 WebSocket");
  refresh();
}
async function toggleHandoff() {
  const target = (currentState && currentState.controlHolder === "PC") ? "PHONE" : "PC";
  const r = await api("/api/handoff", { target });
  toast(r.message || "控制权切换已执行");
  refresh();
}
async function powerOff() {
  if (!confirm("确定要远程关闭 WH-1000XM5 电源吗？")) return;
  const r = await api("/api/power_off", {});
  toast(r.message || "已发送关机指令");
  refresh();
}
async function saveVoiceCfg() {
  await api("/api/notify/settings", { ttsEnabled: document.getElementById("tts-enabled").checked });
  toast("已更新 Windows 语音播报设置");
  refresh();
}
async function sendTestNotif() {
  const r = await api("/api/notify/test", { app: "微信", sender: "小明", text: "耳机协同测试：当前由 Windows 端语音播报通知。" });
  toast(r.message || "已触发测试播报");
  refresh();
}
async function testWhitelist() {
  const r = await api("/api/whitelist/test", {});
  toast(`白名单拦截测试完成：拦截 ${r.blockedCount}/3 条高危帧`);
  refresh();
}
async function clearLogs() {
  await api("/api/logs/clear", {});
  refresh();
}

refresh();
setInterval(refresh, 2500);
</script>
</body>
</html>
"""


def _make_handler(controller: CompanionController):
    class DashboardHandler(BaseHTTPRequestHandler):
        def log_message(self, format: str, *args: Any) -> None:  # noqa: A002
            # Silence verbose default HTTP request logs in console
            return

        def _send_json(self, data: Dict[str, Any], status: int = HTTPStatus.OK) -> None:
            raw = json.dumps(data, ensure_ascii=False).encode("utf-8")
            self.send_response(status)
            self.send_header("Content-Type", "application/json; charset=utf-8")
            self.send_header("Content-Length", str(len(raw)))
            self.send_header("Cache-Control", "no-store")
            self.end_headers()
            self.wfile.write(raw)

        def _send_html(self, html: str, status: int = HTTPStatus.OK) -> None:
            raw = html.encode("utf-8")
            self.send_response(status)
            self.send_header("Content-Type", "text/html; charset=utf-8")
            self.send_header("Content-Length", str(len(raw)))
            self.end_headers()
            self.wfile.write(raw)

        def _read_json_body(self) -> Dict[str, Any]:
            length = int(self.headers.get("Content-Length", "0") or "0")
            if length <= 0:
                return {}
            raw = self.rfile.read(min(length, 1024 * 64))
            if not raw:
                return {}
            obj = json.loads(raw.decode("utf-8"))
            return obj if isinstance(obj, dict) else {}

        def do_GET(self) -> None:  # noqa: N802
            path = urlparse(self.path).path
            if path in ("/", "/index.html"):
                self._send_html(DASHBOARD_HTML)
                return
            if path == "/api/state":
                self._send_json(controller.get_dashboard_snapshot())
                return
            if path == "/api/health":
                self._send_json({"ok": True, "service": "xm5-desktop"})
                return
            self._send_json({"ok": False, "error": "Not found"}, status=HTTPStatus.NOT_FOUND)

        def do_POST(self) -> None:  # noqa: N802
            path = urlparse(self.path).path
            try:
                body = self._read_json_body()
                ok, msg, extra = self._dispatch_post(path, body)
                resp = {"ok": ok, "message": msg, **extra}
                self._send_json(resp, status=HTTPStatus.OK if ok else HTTPStatus.BAD_REQUEST)
            except Exception as exc:
                self._send_json({"ok": False, "message": str(exc)}, status=HTTPStatus.BAD_REQUEST)

        def _dispatch_post(self, path: str, body: Dict[str, Any]) -> Tuple[bool, str, Dict[str, Any]]:
            if path == "/api/ambient":
                mode = AmbientSoundMode(str(body.get("mode", "NOISE_CANCELING")).upper())
                level = int(body.get("level", 12))
                focus = bool(body.get("focusOnVoice", False))
                ok, msg = controller.set_ambient_sound(mode, level, focus)
                return ok, msg, {}

            if path == "/api/eq":
                if "bands" in body:
                    bands = [int(x) for x in body.get("bands", [0, 0, 0, 0, 0])]
                    cb = int(body.get("clearBass", 0))
                    ok, msg = controller.set_custom_eq(bands, cb)
                    return ok, msg, {}
                preset = EqPreset(str(body.get("preset", "OFF")).upper())
                ok, msg = controller.set_eq_preset(preset)
                return ok, msg, {}

            if path == "/api/dsee":
                ok, msg = controller.set_dsee_extreme(bool(body.get("enabled", True)))
                return ok, msg, {}

            if path == "/api/speak_to_chat":
                enabled = bool(body.get("enabled", False))
                sens = SpeakToChatSensitivity(str(body.get("sensitivity", "AUTO")).upper())
                dur = SpeakToChatDuration(str(body.get("duration", "STANDARD_15S")).upper())
                ok, msg = controller.set_speak_to_chat(enabled, sens, dur)
                return ok, msg, {}

            if path == "/api/connection_quality":
                mode = ConnectionQualityMode(str(body.get("mode", "SOUND_QUALITY")).upper())
                ok, msg = controller.set_connection_quality(mode)
                return ok, msg, {}

            if path == "/api/multipoint/switch":
                mac = str(body.get("macAddress", "")).strip()
                ok, msg = controller.switch_active_audio_device(mac)
                return ok, msg, {}

            if path == "/api/power_off":
                ok, msg = controller.power_off()
                return ok, msg, {}

            if path == "/api/ws/connect":
                url = str(body.get("url", "")).strip()
                if not url:
                    return False, "请填写手机 WebSocket 地址（例如 ws://192.168.1.100:18556）", {}
                controller.connect_ws(url)
                return True, f"正在连接 {url}", {}

            if path == "/api/ws/disconnect":
                controller.disconnect_ws()
                return True, "已断开手机 LAN WebSocket", {}

            if path == "/api/handoff":
                target_str = str(body.get("target", "PC")).upper()
                target = ControlHolder.PC if target_str == "PC" else ControlHolder.PHONE
                ok, msg = controller.request_control_handoff(target, reason="dashboard_button")
                return ok, msg, {"controlHolder": controller.control_holder.value}

            if path == "/api/notify/settings":
                cfg = controller.voice.update_config(
                    enabled=body.get("ttsEnabled"),
                    only_when_pc_active=body.get("onlyWhenPcActive"),
                    rate=body.get("rate"),
                    volume=body.get("volume"),
                )
                return True, "语音播报设置已更新", {"voiceNotify": cfg.to_dict()}

            if path == "/api/notify/test":
                item = controller.handle_notification(
                    app=str(body.get("app", "微信")),
                    sender=str(body.get("sender", "测试联系人")),
                    text=str(body.get("text", "这是一条来自 XM5 Connect 电脑端的语音播报测试。")),
                    speak=True,
                    force_speak=True,
                )
                return True, "已触发测试通知播报", {"notification": item.to_dict()}

            if path == "/api/whitelist/test":
                results = controller.test_whitelist_block()
                blocked_count = sum(1 for r in results if not r["allowed"])
                return True, f"白名单已成功拦截 {blocked_count}/{len(results)} 条高危指令", {
                    "blockedCount": blocked_count,
                    "results": results,
                }

            if path == "/api/logs/clear":
                controller.backend.clear_logs()
                return True, "协议日志已清空", {}

            return False, f"Unknown API endpoint: {path}", {}

    return DashboardHandler


class DashboardServer:
    """Managed threaded HTTP server hosting the XM5 Connect dark web dashboard."""

    def __init__(
        self,
        controller: CompanionController,
        host: str = "127.0.0.1",
        port: int = 18555,
    ) -> None:
        self._controller = controller
        self._host = host
        self._port = port
        self._httpd: Optional[ThreadingHTTPServer] = None
        self._thread: Optional[threading.Thread] = None

    @property
    def url(self) -> str:
        port = self._httpd.server_port if self._httpd else self._port
        return f"http://{self._host}:{port}"

    def start(self) -> None:
        handler_cls = _make_handler(self._controller)
        self._httpd = ThreadingHTTPServer((self._host, self._port), handler_cls)
        self._port = self._httpd.server_port
        self._thread = threading.Thread(
            target=self._httpd.serve_forever,
            name="xm5-web-dashboard",
            daemon=True,
        )
        self._thread.start()

    def stop(self) -> None:
        if self._httpd is not None:
            self._httpd.shutdown()
            self._httpd.server_close()
            self._httpd = None
        if self._thread is not None and self._thread.is_alive():
            self._thread.join(timeout=2.0)
            self._thread = None
