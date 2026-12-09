#!/usr/bin/env python3
"""
Maru Cam PC Control Hub — Multi-Camera Edition (PC-only controls).

Run on Windows PC:
    py maru_cam_pc.py
Then open http://127.0.0.1:8089/

Handles ALL Linklemo cameras on WiFi simultaneously (e.g. 192.168.8.150 & 192.168.8.178):
  - Side-by-side live view for every discovered Linklemo camera
  - Global "ALL PRIVACY OFF / RESUME ALL" + per-camera Privacy Mode toggles
  - Per-camera Night Vision (IR), Flip/Rotate, Custom Nicknames, and 1-Click Snapshots
  - Auto-discovers & coordinates with Maru Cam Android tablets/phones (UDP/TCP 20191)
    so PC and Android never fight over a camera's single TCP stream slot!
"""
import json
import os
import socket
import sys
import threading
import time
import urllib.request
from datetime import datetime
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
from pathlib import Path

HERE = Path(__file__).resolve().parent
sys.path.insert(0, str(HERE))
import pprpc_client as P

ANDROID_PORT = 20191
DISCOVERY_MAGIC = b"MARUCAM_WHOIS"
HTTP_HOST = "127.0.0.1"
HTTP_PORT = int(sys.argv[1]) if len(sys.argv) > 1 else 8089

CONFIG_DIR = Path(os.environ.get("LOCALAPPDATA", str(HERE))) / "MaruCam"
CONFIG_FILE = CONFIG_DIR / "pc_hub_config.json"
SNAPSHOT_DIR = Path.home() / "Pictures" / "MaruCam"


class HubState:
    def __init__(self):
        self.lock = threading.Lock()
        self.cameras = {}       # did -> CameraStreamWorker
        self.receivers = {}     # android_ip -> dict
        self.config = self._load_config()

    def _load_config(self):
        try:
            if CONFIG_FILE.exists():
                return json.loads(CONFIG_FILE.read_text(encoding="utf-8"))
        except Exception:
            pass
        return {"names": {}, "privacy": {}}

    def _save_config(self):
        try:
            CONFIG_DIR.mkdir(parents=True, exist_ok=True)
            CONFIG_FILE.write_text(json.dumps(self.config, indent=2), encoding="utf-8")
        except Exception:
            pass

    def friendly_name(self, did: str, index: int) -> str:
        return self.config.setdefault("names", {}).get(did) or f"Camera {index}"

    def set_name(self, did: str, name: str):
        with self.lock:
            self.config.setdefault("names", {})[did] = name.strip()
            self._save_config()

    def scan_all(self):
        cams = P.discover_cameras(timeout=2.4)
        rx = discover_android_receivers(timeout=1.4)
        with self.lock:
            for c in cams:
                did = c["did"]
                if did in self.cameras:
                    self.cameras[did].update_info(c["ip"], c["secret"], c["fw"])
                else:
                    w = P.CameraStreamWorker(
                        did=did, ip=c["ip"], secret=c["secret"], fw=c["fw"], port=c["port"]
                    )
                    saved_priv = bool(self.config.setdefault("privacy", {}).get(did, False))
                    if saved_priv:
                        w.set_privacy(True)
                    self.cameras[did] = w
            self.receivers = {r["ip"]: r for r in rx}
        return self.snapshot_status()

    def receiver_for_camera(self, did: str, ip: str):
        """Return an online Android receiver IP if it is already streaming this camera."""
        for r_ip, info in list(self.receivers.items()):
            if info.get("privacyMode"):
                continue
            if info.get("cameraDid") == did or info.get("cameraIp") == ip:
                if info.get("connectionState") == "STREAMING":
                    return r_ip
        return None

    def set_camera_privacy(self, did: str, enabled: bool):
        with self.lock:
            self.config.setdefault("privacy", {})[did] = bool(enabled)
            self._save_config()
            w = self.cameras.get(did)
            cam_ip = w.ip if w else ""
        if w:
            w.set_privacy(bool(enabled))
        # Forward privacy toggle to any Android receiver watching this camera
        for r_ip, info in list(self.receivers.items()):
            if info.get("cameraDid") == did or info.get("cameraIp") == cam_ip or not info.get("cameraDid"):
                try:
                    updated = proxy_android_json(r_ip, "POST", "/api/privacy", {"enabled": bool(enabled)})
                    updated["ip"] = r_ip
                    with self.lock:
                        self.receivers[r_ip] = updated
                except Exception:
                    pass

    def set_all_privacy(self, enabled: bool):
        with self.lock:
            dids = list(self.cameras.keys())
            r_ips = list(self.receivers.keys())
            for did in dids:
                self.config.setdefault("privacy", {})[did] = bool(enabled)
                self.cameras[did].set_privacy(bool(enabled))
            self._save_config()
        for r_ip in r_ips:
            try:
                updated = proxy_android_json(r_ip, "POST", "/api/privacy", {"enabled": bool(enabled)})
                updated["ip"] = r_ip
                with self.lock:
                    self.receivers[r_ip] = updated
            except Exception:
                pass

    def send_camera_control(self, did: str, payload: dict):
        with self.lock:
            w = self.cameras.get(did)
            cam_ip = w.ip if w else ""
        # Prefer sending via active Android receiver if one holds the camera slot
        r_ip = self.receiver_for_camera(did, cam_ip)
        if r_ip:
            try:
                updated = proxy_android_json(r_ip, "POST", "/api/control", payload)
                updated["ip"] = r_ip
                with self.lock:
                    self.receivers[r_ip] = updated
                if w:
                    if "nightMode" in payload:
                        w.night_mode = int(payload["nightMode"])
                    if "flipMode" in payload:
                        w.flip_mode = int(payload["flipMode"])
                return True
            except Exception:
                pass
        if w:
            if "nightMode" in payload:
                w.send_control(P.CMD_NIGHT_SET, int(payload["nightMode"]))
            if "flipMode" in payload:
                w.send_control(P.CMD_FLIP_SET, int(payload["flipMode"]))
            return True
        return False

    def save_snapshot(self, did: str):
        with self.lock:
            w = self.cameras.get(did)
        if not w or not w.jpeg:
            return None
        SNAPSHOT_DIR.mkdir(parents=True, exist_ok=True)
        stamp = datetime.now().strftime("%Y%m%d_%H%M%S")
        out = SNAPSHOT_DIR / f"marucam_{did[-6:]}_{stamp}.jpg"
        out.write_bytes(w.jpeg)
        return str(out)

    def refresh_android_receivers(self):
        for r_ip in list(self.receivers.keys()):
            try:
                st = proxy_android_json(r_ip, "GET", "/api/status", timeout=2.0)
                st["ip"] = r_ip
                with self.lock:
                    self.receivers[r_ip] = st
            except Exception:
                pass

    def snapshot_status(self):
        with self.lock:
            ordered = sorted(self.cameras.values(), key=lambda c: c.ip)
            cam_list = []
            for idx, w in enumerate(ordered, start=1):
                relay_ip = self.receiver_for_camera(w.did, w.ip)
                cam_list.append({
                    "did": w.did,
                    "name": self.friendly_name(w.did, idx),
                    "ip": w.ip,
                    "fw": w.fw,
                    "privacyMode": w.privacy_mode,
                    "connected": bool(relay_ip) or w.connected,
                    "viaAndroid": relay_ip,
                    "fps": round(w.fps, 1),
                    "battery": w.battery,
                    "nightMode": w.night_mode,
                    "flipMode": w.flip_mode,
                    "error": w.error,
                })
            rx_list = list(self.receivers.values())
        all_priv = bool(cam_list) and all(c["privacyMode"] for c in cam_list)
        return {
            "cameras": cam_list,
            "receivers": rx_list,
            "allPrivacy": all_priv,
        }


def discover_android_receivers(timeout: float = 1.4):
    found = {}
    s = socket.socket(socket.AF_INET, socket.SOCK_DGRAM)
    s.setsockopt(socket.SOL_SOCKET, socket.SO_BROADCAST, 1)
    s.setsockopt(socket.SOL_SOCKET, socket.SO_REUSEADDR, 1)
    s.settimeout(0.3)
    try:
        for _ in range(2):
            for dst in ("255.255.255.255", "192.168.8.255"):
                try:
                    s.sendto(DISCOVERY_MAGIC, (dst, ANDROID_PORT))
                except OSError:
                    pass
            end = time.time() + (timeout / 2.0)
            while time.time() < end:
                try:
                    data, addr = s.recvfrom(4096)
                    info = json.loads(data.decode("utf-8", "ignore"))
                    if info.get("app") == "maru-cam":
                        ip = addr[0]
                        try:
                            full = proxy_android_json(ip, "GET", "/api/status", timeout=1.5)
                            full["ip"] = ip
                            found[ip] = full
                        except Exception:
                            info["ip"] = ip
                            found[ip] = info
                except socket.timeout:
                    continue
                except Exception:
                    continue
    finally:
        s.close()
    return list(found.values())


def proxy_android_json(ip: str, method: str, path: str, payload=None, timeout: float = 3.0):
    url = f"http://{ip}:{ANDROID_PORT}{path}"
    data = json.dumps(payload).encode("utf-8") if payload is not None else None
    headers = {"Content-Type": "application/json"} if data is not None else {}
    req = urllib.request.Request(url, data=data, headers=headers, method=method)
    with urllib.request.urlopen(req, timeout=timeout) as r:
        return json.loads(r.read().decode("utf-8", "ignore"))


HUB = HubState()

HTML_PAGE = """<!doctype html>
<html lang="en">
<head>
<meta charset="utf-8">
<meta name="viewport" content="width=device-width,initial-scale=1">
<title>Maru Cam · PC Control Hub</title>
<style>
  :root {
    --bg: #0a0c10; --card: #131720; --elev: #1c2331; --border: #283244;
    --accent: #38bdf8; --accent-soft: #123045; --red: #ef4444; --red-soft: #3a1418;
    --amber: #f59e0b; --text: #f1f5f9; --muted: #94a3b8;
  }
  * { box-sizing: border-box; }
  body { margin: 0; font-family: system-ui, -apple-system, Segoe UI, Roboto, sans-serif; background: var(--bg); color: var(--text); }
  .container { max-width: 1380px; margin: 0 auto; padding: 18px; display: flex; flex-direction: column; gap: 16px; }
  .topbar { background: var(--card); border: 1px solid var(--border); border-radius: 16px; padding: 14px 18px; display: flex; align-items: center; justify-content: space-between; flex-wrap: wrap; gap: 12px; }
  .brand { display: flex; align-items: center; gap: 10px; font-size: 19px; font-weight: 700; }
  .pill { font-size: 12px; padding: 4px 10px; border-radius: 999px; background: var(--elev); color: var(--muted); font-weight: 600; }
  .pill.live { background: var(--accent-soft); color: var(--accent); }
  .pill.priv { background: var(--red-soft); color: #fca5a5; }
  .grid { display: grid; gap: 16px; grid-template-columns: repeat(auto-fit, minmax(460px, 1fr)); }
  @media (max-width: 540px) { .grid { grid-template-columns: 1fr; } }
  .card { background: var(--card); border: 1px solid var(--border); border-radius: 16px; padding: 14px; display: flex; flex-direction: column; gap: 12px; }
  .card.priv { border-color: #7f1d1d; }
  .cam-head { display: flex; align-items: center; justify-content: space-between; gap: 8px; flex-wrap: wrap; }
  .cam-title { display: flex; align-items: center; gap: 8px; font-weight: 700; font-size: 15px; }
  .viewport { width: 100%; aspect-ratio: 4/3; background: #000; border-radius: 12px; overflow: hidden; position: relative; display: flex; align-items: center; justify-content: center; }
  .viewport img { width: 100%; height: 100%; object-fit: contain; display: block; }
  .priv-cover { text-align: center; padding: 24px; color: var(--muted); }
  .priv-cover h3 { margin: 0 0 6px; color: var(--text); font-size: 17px; }
  .overlay-tl { position: absolute; top: 10px; left: 10px; display: flex; gap: 6px; }
  .overlay-tr { position: absolute; top: 10px; right: 10px; display: flex; gap: 6px; }
  .badge { background: rgba(10,12,16,0.82); color: var(--text); font-size: 11px; font-weight: 600; padding: 4px 9px; border-radius: 999px; }
  .row { display: flex; gap: 8px; flex-wrap: wrap; align-items: center; }
  .btn { border: 1px solid var(--border); background: var(--elev); color: var(--text); padding: 8px 12px; border-radius: 10px; cursor: pointer; font-weight: 600; font-size: 12px; text-decoration: none; display: inline-flex; align-items: center; gap: 5px; }
  .btn:hover { border-color: var(--accent); }
  .btn.active { background: var(--accent-soft); border-color: var(--accent); color: #e0f2fe; }
  .btn.primary { background: var(--accent); border-color: var(--accent); color: #04131e; }
  .btn.danger { background: var(--red); border-color: var(--red); color: #fff; }
  .btn.sm { padding: 6px 10px; font-size: 11px; }
  .ctrl-group { display: flex; flex-direction: column; gap: 6px; }
  .lbl { font-size: 11px; color: var(--muted); text-transform: uppercase; letter-spacing: 0.04em; }
  .toast { position: fixed; bottom: 18px; right: 18px; background: var(--elev); border: 1px solid var(--accent); color: var(--text); padding: 10px 16px; border-radius: 12px; font-size: 13px; display: none; z-index: 99; }
</style>
</head>
<body>
<div class="container">
  <div class="topbar">
    <div class="brand">
      <span>Maru Cam · PC Control Hub</span>
      <span id="camCountPill" class="pill">Scanning...</span>
    </div>
    <div class="row">
      <button class="btn" onclick="rescan()">Scan WiFi</button>
      <button id="allPrivBtn" class="btn danger" onclick="toggleAllPrivacy()">Turn OFF All (Privacy)</button>
    </div>
  </div>

  <div id="camGrid" class="grid"></div>

  <div id="rxSection" class="card" style="display:none">
    <div style="font-weight:700;font-size:15px">Connected Android Offload Receivers (MatePad / Phones)</div>
    <div id="rxList" class="row" style="gap:12px"></div>
  </div>
</div>
<div id="toast" class="toast"></div>

<script>
let state = { cameras: [], receivers: [], allPrivacy: false };
let prevConnected = {};

function scheduleImgReload(did) {
  setTimeout(() => {
    const img = document.getElementById('img_' + did);
    const cam = state.cameras.find(c => c.did === did);
    if (img && cam && !cam.privacyMode) {
      img.src = `/cam/${did}/stream.mjpg?t=${Date.now()}`;
    }
  }, 1800);
}

function showToast(msg) {
  const t = document.getElementById('toast');
  t.textContent = msg;
  t.style.display = 'block';
  clearTimeout(window._tt);
  window._tt = setTimeout(() => { t.style.display = 'none'; }, 2800);
}

async function fetchStatus(forceRebuild = false) {
  const r = await fetch('/api/status');
  const next = await r.json();
  const prevKeys = state.cameras.map(c => c.did + ':' + c.privacyMode).join('|');
  const nextKeys = next.cameras.map(c => c.did + ':' + c.privacyMode).join('|');
  state = next;
  renderTopbar();
  if (forceRebuild || prevKeys !== nextKeys) {
    renderGrid();
  } else {
    patchMetrics();
  }
  renderReceivers();
}

async function rescan() {
  showToast('Scanning WiFi for Linklemo cameras & Android receivers...');
  const r = await fetch('/api/scan', { method: 'POST' });
  state = await r.json();
  renderTopbar();
  renderGrid();
  renderReceivers();
  showToast(`Found ${state.cameras.length} camera(s), ${state.receivers.length} receiver(s)`);
}

function renderTopbar() {
  const pill = document.getElementById('camCountPill');
  const btn = document.getElementById('allPrivBtn');
  pill.textContent = `${state.cameras.length} Camera(s) · ${state.receivers.length} Android`;
  pill.className = state.allPrivacy ? 'pill priv' : 'pill live';
  if (state.allPrivacy) {
    btn.textContent = 'Resume All Cameras';
    btn.className = 'btn primary';
  } else {
    btn.textContent = 'Turn OFF All (Privacy)';
    btn.className = 'btn danger';
  }
}

function renderGrid() {
  const grid = document.getElementById('camGrid');
  if (!state.cameras.length) {
    grid.innerHTML = '<div class="card"><div class="priv-cover"><h3>No cameras found yet</h3>Click "Scan WiFi" to discover Linklemo cameras on your network.</div></div>';
    return;
  }
  grid.innerHTML = state.cameras.map(c => `
    <div class="card ${c.privacyMode ? 'priv' : ''}" id="card_${c.did}">
      <div class="cam-head">
        <div class="cam-title">
          <span id="name_${c.did}">${esc(c.name)}</span>
          <button class="btn sm" onclick="renameCam('${c.did}', '${esc(c.name)}')">Rename</button>
        </div>
        <div class="row">
          <a class="btn sm" href="/cam/${c.did}/stream.mjpg" target="_blank">Raw Feed</a>
          <button class="btn sm ${c.privacyMode ? 'primary' : 'danger'}" onclick="toggleCamPrivacy('${c.did}', ${!c.privacyMode})">
            ${c.privacyMode ? 'Resume' : 'Privacy OFF'}
          </button>
        </div>
      </div>

      <div class="viewport">
        ${c.privacyMode ? `
          <div class="priv-cover">
            <h3>Privacy Mode ON</h3>
            <div>Camera disconnected & paused</div>
          </div>
        ` : `
          <img id="img_${c.did}" src="/cam/${c.did}/stream.mjpg?t=${Date.now()}" alt="${esc(c.name)}" onerror="scheduleImgReload('${c.did}')">
        `}
        <div class="overlay-tl">
          <span class="badge" id="fps_${c.did}">${c.privacyMode ? 'PRIVACY OFF' : (c.connected ? `LIVE · ${Math.round(c.fps)} FPS` : 'CONNECTING...')}</span>
          ${c.viaAndroid ? `<span class="badge">Via Android (${c.viaAndroid})</span>` : ''}
        </div>
        <div class="overlay-tr">
          <span class="badge">${c.ip}</span>
          ${c.battery != null ? `<span class="badge" id="bat_${c.did}">BAT ${c.battery}%</span>` : `<span class="badge" id="bat_${c.did}" style="display:none"></span>`}
        </div>
      </div>

      <div class="row" style="justify-content:space-between">
        <div class="ctrl-group">
          <span class="lbl">Night Vision (IR)</span>
          <div class="row">
            ${[3,1,2].map((v,i) => `<button class="btn sm ${c.nightMode===v?'active':''}" onclick="camCtrl('${c.did}', {nightMode:${v}})">${['Auto','On','Off'][i]}</button>`).join('')}
          </div>
        </div>
        <div class="ctrl-group">
          <span class="lbl">Flip / Rotate</span>
          <div class="row">
            ${[1,2,3,4].map((v,i) => `<button class="btn sm ${c.flipMode===v?'active':''}" onclick="camCtrl('${c.did}', {flipMode:${v}})">${['Normal','Mirror','Flip V','180°'][i]}</button>`).join('')}
          </div>
        </div>
        <div class="ctrl-group">
          <span class="lbl">Capture</span>
          <div class="row">
            <button class="btn sm" onclick="snapCam('${c.did}')">Snapshot</button>
          </div>
        </div>
      </div>
    </div>
  `).join('');
}

function patchMetrics() {
  state.cameras.forEach(c => {
    const wasConn = prevConnected[c.did];
    prevConnected[c.did] = c.connected;
    if (!wasConn && c.connected && !c.privacyMode) {
      const img = document.getElementById('img_' + c.did);
      if (img) img.src = `/cam/${c.did}/stream.mjpg?t=${Date.now()}`;
    }
    const fpsEl = document.getElementById('fps_' + c.did);
    if (fpsEl) {
      fpsEl.textContent = c.privacyMode ? 'PRIVACY OFF' : (c.connected ? `LIVE · ${Math.round(c.fps)} FPS` : 'CONNECTING...');
    }
    const batEl = document.getElementById('bat_' + c.did);
    if (batEl && c.battery != null) {
      batEl.style.display = 'inline-block';
      batEl.textContent = `BAT ${c.battery}%`;
    }
  });
}

function renderReceivers() {
  const sec = document.getElementById('rxSection');
  const list = document.getElementById('rxList');
  if (!state.receivers.length) {
    sec.style.display = 'none';
    return;
  }
  sec.style.display = 'flex';
  list.innerHTML = state.receivers.map(r => {
    const mb = ((r.totalStorageBytes || 0) / (1024*1024)).toFixed(1);
    return `
      <div class="card" style="min-width:290px;flex:1;background:var(--elev)">
        <div class="cam-head">
          <strong>${esc(r.device || 'Android')} (${r.ip})</strong>
          <span class="pill ${r.privacyMode ? 'priv' : 'live'}">${r.privacyMode ? 'PRIVACY OFF' : (r.connectionState || 'ONLINE')}</span>
        </div>
        <div style="font-size:12px;color:var(--muted)">
          Watching: ${r.cameraIp || 'auto'} · Clips today: ${r.clipsToday || 0} · Vault: ${mb} MB
        </div>
        <div class="row">
          <button class="btn sm ${r.privacyMode ? 'primary' : 'danger'}" onclick="rxPrivacy('${r.ip}', ${!r.privacyMode})">
            ${r.privacyMode ? 'Resume Receiver' : 'Pause Receiver'}
          </button>
          <button class="btn sm" onclick="rxControl('${r.ip}', {motionThresholdPercent:1.0,pixelDelta:20})">Sens: High</button>
          <button class="btn sm" onclick="rxControl('${r.ip}', {motionThresholdPercent:2.2,pixelDelta:26})">Med</button>
          <button class="btn sm" onclick="rxControl('${r.ip}', {motionThresholdPercent:5.0,pixelDelta:34})">Low</button>
        </div>
      </div>
    `;
  }).join('');
}

function esc(s) { return String(s||'').replace(/[&<>"']/g, m => ({'&':'&amp;','<':'&lt;','>':'&gt;','"':'&quot;',"'":'&#39;'}[m])); }

async function toggleAllPrivacy() {
  const next = !state.allPrivacy;
  const r = await fetch('/api/privacy/all', {
    method: 'POST', headers: {'Content-Type':'application/json'}, body: JSON.stringify({enabled: next})
  });
  state = await r.json();
  renderTopbar(); renderGrid(); renderReceivers();
  showToast(next ? 'All cameras turned OFF (Privacy Mode)' : 'Resumed all cameras');
}

async function toggleCamPrivacy(did, enabled) {
  const r = await fetch(`/api/camera/${did}/privacy`, {
    method: 'POST', headers: {'Content-Type':'application/json'}, body: JSON.stringify({enabled})
  });
  state = await r.json();
  renderTopbar(); renderGrid(); renderReceivers();
}

async function camCtrl(did, payload) {
  const r = await fetch(`/api/camera/${did}/control`, {
    method: 'POST', headers: {'Content-Type':'application/json'}, body: JSON.stringify(payload)
  });
  state = await r.json();
  renderGrid();
  showToast('Applied camera setting');
}

async function snapCam(did) {
  const r = await fetch(`/api/camera/${did}/snapshot`, { method: 'POST' });
  const d = await r.json();
  showToast(d.path ? `Saved snapshot: ${d.path}` : 'No frame available yet');
}

async function renameCam(did, current) {
  const name = prompt('Camera name:', current);
  if (!name || !name.trim()) return;
  const r = await fetch(`/api/camera/${did}/rename`, {
    method: 'POST', headers: {'Content-Type':'application/json'}, body: JSON.stringify({name: name.trim()})
  });
  state = await r.json();
  renderGrid();
}

async function rxPrivacy(ip, enabled) {
  await fetch(`/api/receiver/${ip}/privacy`, {
    method: 'POST', headers: {'Content-Type':'application/json'}, body: JSON.stringify({enabled})
  });
  fetchStatus(true);
}

async function rxControl(ip, payload) {
  await fetch(`/api/receiver/${ip}/control`, {
    method: 'POST', headers: {'Content-Type':'application/json'}, body: JSON.stringify(payload)
  });
  showToast('Updated receiver sensitivity');
  fetchStatus(false);
}

fetchStatus(true);
setInterval(() => fetchStatus(false), 3000);
</script>
</body>
</html>
"""


class PcHubHandler(BaseHTTPRequestHandler):
    def log_message(self, fmt, *args):
        pass

    def _send_json(self, code, obj):
        body = json.dumps(obj).encode("utf-8")
        self.send_response(code)
        self.send_header("Content-Type", "application/json; charset=utf-8")
        self.send_header("Content-Length", str(len(body)))
        self.end_headers()
        self.wfile.write(body)

    def _read_json(self):
        ln = int(self.headers.get("Content-Length", "0") or "0")
        raw = self.rfile.read(ln) if ln > 0 else b""
        return json.loads(raw.decode("utf-8", "ignore")) if raw else {}

    def do_GET(self):
        path = self.path.split("?", 1)[0]
        if path in ("/", "/index.html"):
            body = HTML_PAGE.encode("utf-8")
            self.send_response(200)
            self.send_header("Content-Type", "text/html; charset=utf-8")
            self.send_header("Content-Length", str(len(body)))
            self.end_headers()
            self.wfile.write(body)
            return

        if path == "/api/status":
            HUB.refresh_android_receivers()
            self._send_json(200, HUB.snapshot_status())
            return

        if path.startswith("/cam/") and path.endswith("/stream.mjpg"):
            did = path[len("/cam/") : -len("/stream.mjpg")]
            with HUB.lock:
                w = HUB.cameras.get(did)
            if not w:
                self.send_error(404)
                return
            if w.privacy_mode:
                self.send_error(423, "Privacy Mode Active")
                return

            # If an Android receiver is already streaming this camera, relay from it to share the socket
            relay_ip = HUB.receiver_for_camera(w.did, w.ip)
            if relay_ip:
                try:
                    req = urllib.request.Request(f"http://{relay_ip}:{ANDROID_PORT}/stream.mjpg")
                    with urllib.request.urlopen(req, timeout=6) as up:
                        self.send_response(200)
                        self.send_header("Cache-Control", "no-store")
                        self.send_header("Content-Type", "multipart/x-mixed-replace; boundary=frame")
                        self.end_headers()
                        while not w.privacy_mode:
                            chunk = up.read(16384)
                            if not chunk:
                                break
                            self.wfile.write(chunk)
                            self.wfile.flush()
                    return
                except Exception:
                    pass

            self.send_response(200)
            self.send_header("Cache-Control", "no-store, no-cache, must-revalidate")
            self.send_header("Pragma", "no-cache")
            self.send_header("Content-Type", "multipart/x-mixed-replace; boundary=frame")
            self.end_headers()
            w.acquire()
            last_seq = 0
            try:
                while not w.privacy_mode and not w.stop_flag:
                    jpg, last_seq = w.wait_next(last_seq, timeout=4.0)
                    if not jpg:
                        continue
                    hdr = (
                        b"--frame\r\n"
                        b"Content-Type: image/jpeg\r\n"
                        b"Content-Length: " + str(len(jpg)).encode() + b"\r\n\r\n"
                    )
                    self.wfile.write(hdr + jpg + b"\r\n")
                    self.wfile.flush()
            except (BrokenPipeError, ConnectionResetError, ConnectionAbortedError, OSError):
                pass
            finally:
                w.release()
            return

        self.send_error(404)

    def do_POST(self):
        path = self.path.split("?", 1)[0]
        payload = self._read_json()

        if path == "/api/scan":
            self._send_json(200, HUB.scan_all())
            return

        if path == "/api/privacy/all":
            HUB.set_all_privacy(bool(payload.get("enabled", True)))
            self._send_json(200, HUB.snapshot_status())
            return

        if path.startswith("/api/camera/"):
            rest = path[len("/api/camera/") :].split("/")
            if len(rest) == 2:
                did, action = rest
                if action == "privacy":
                    HUB.set_camera_privacy(did, bool(payload.get("enabled", True)))
                    self._send_json(200, HUB.snapshot_status())
                    return
                if action == "control":
                    HUB.send_camera_control(did, payload)
                    self._send_json(200, HUB.snapshot_status())
                    return
                if action == "rename":
                    HUB.set_name(did, str(payload.get("name", "")))
                    self._send_json(200, HUB.snapshot_status())
                    return
                if action == "snapshot":
                    out = HUB.save_snapshot(did)
                    self._send_json(200, {"path": out})
                    return

        if path.startswith("/api/receiver/"):
            rest = path[len("/api/receiver/") :].split("/")
            if len(rest) == 2:
                r_ip, action = rest
                try:
                    if action == "privacy":
                        res = proxy_android_json(r_ip, "POST", "/api/privacy", payload)
                    elif action == "control":
                        res = proxy_android_json(r_ip, "POST", "/api/control", payload)
                    else:
                        self._send_json(404, {"error": "unknown"})
                        return
                    res["ip"] = r_ip
                    with HUB.lock:
                        HUB.receivers[r_ip] = res
                    self._send_json(200, HUB.snapshot_status())
                except Exception as e:
                    self._send_json(502, {"error": str(e)})
                return

        self._send_json(404, {"error": "not_found"})


def main():
    print("[Maru Cam PC Hub] Discovering Linklemo cameras & Android receivers on WiFi...", flush=True)
    st = HUB.scan_all()
    print(
        f"[Maru Cam PC Hub] Found {len(st['cameras'])} camera(s): "
        + ", ".join(f"{c['name']}@{c['ip']}" for c in st["cameras"]),
        flush=True,
    )
    srv = ThreadingHTTPServer((HTTP_HOST, HTTP_PORT), PcHubHandler)
    print(f"[Maru Cam PC Hub] Listening on http://{HTTP_HOST}:{HTTP_PORT}/", flush=True)
    try:
        srv.serve_forever()
    except KeyboardInterrupt:
        pass
    finally:
        for w in list(HUB.cameras.values()):
            w.stop()
        srv.server_close()


if __name__ == "__main__":
    main()
