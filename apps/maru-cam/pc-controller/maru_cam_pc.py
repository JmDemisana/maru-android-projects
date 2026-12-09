#!/usr/bin/env python3
"""
Maru Cam PC Control Hub (PC-only controls for Huawei MatePad / Android Maru Cam).
Run on Windows PC:
    py maru_cam_pc.py
Then open http://127.0.0.1:8089/

Discovers all running Maru Cam Android devices on WiFi (UDP 20191) and lets you:
  - Toggle Privacy Mode ON/OFF on all connected tablets/phones in one click
  - Adjust Night Vision (IR), Flip, Motion Sensitivity, Buffer, and Storage Cap
  - Trigger Manual Recording or Snapshots
  - View the live stream relayed from the tablet (when Privacy Mode is OFF)
"""
import json
import socket
import threading
import time
import urllib.request
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer

CONTROL_PORT = 20191
DISCOVERY_MAGIC = b"MARUCAM_WHOIS"
HTTP_HOST = "127.0.0.1"
HTTP_PORT = 8089


def discover_receivers(timeout=1.6):
    found = {}
    s = socket.socket(socket.AF_INET, socket.SOCK_DGRAM)
    s.setsockopt(socket.SOL_SOCKET, socket.SO_BROADCAST, 1)
    s.setsockopt(socket.SOL_SOCKET, socket.SO_REUSEADDR, 1)
    s.settimeout(0.35)
    try:
        for _ in range(2):
            for dst in ("255.255.255.255", "192.168.8.255"):
                try:
                    s.sendto(DISCOVERY_MAGIC, (dst, CONTROL_PORT))
                except OSError:
                    pass
            end = time.time() + (timeout / 2.0)
            while time.time() < end:
                try:
                    data, addr = s.recvfrom(4096)
                    info = json.loads(data.decode("utf-8", "ignore"))
                    if info.get("app") == "maru-cam":
                        info["ip"] = addr[0]
                        found[addr[0]] = info
                except socket.timeout:
                    continue
                except Exception:
                    continue
    finally:
        s.close()
    return list(found.values())


def proxy_json(ip, method, path, payload=None, timeout=3.0):
    url = f"http://{ip}:{CONTROL_PORT}{path}"
    data = json.dumps(payload).encode("utf-8") if payload is not None else None
    headers = {"Content-Type": "application/json"} if data is not None else {}
    req = urllib.request.Request(url, data=data, headers=headers, method=method)
    with urllib.request.urlopen(req, timeout=timeout) as r:
        return json.loads(r.read().decode("utf-8", "ignore"))


HTML_PAGE = """<!doctype html>
<html lang="en">
<head>
<meta charset="utf-8">
<meta name="viewport" content="width=device-width,initial-scale=1">
<title>Maru Cam · PC Control Hub</title>
<style>
  :root {
    --bg: #0a0c10; --card: #131720; --elev: #1c2331; --border: #283244;
    --accent: #38bdf8; --red: #ef4444; --amber: #f59e0b; --text: #f1f5f9; --muted: #94a3b8;
  }
  * { box-sizing: border-box; }
  body { margin: 0; font-family: system-ui, -apple-system, Segoe UI, Roboto, sans-serif; background: var(--bg); color: var(--text); }
  .wrap { max-width: 1120px; margin: 0 auto; padding: 20px; display: grid; gap: 16px; grid-template-columns: 1.35fr 1fr; }
  @media (max-width: 860px) { .wrap { grid-template-columns: 1fr; } }
  .card { background: var(--card); border: 1px solid var(--border); border-radius: 16px; padding: 16px; }
  .header { grid-column: 1 / -1; display: flex; align-items: center; justify-content: space-between; gap: 12px; flex-wrap: wrap; }
  .title { font-size: 20px; font-weight: 700; display: flex; align-items: center; gap: 10px; }
  .pill { font-size: 12px; padding: 4px 10px; border-radius: 999px; background: var(--elev); color: var(--muted); }
  .pill.live { background: #103247; color: var(--accent); }
  .pill.priv { background: #3a1418; color: #fca5a5; }
  .feed-box { width: 100%; aspect-ratio: 4/3; background: #000; border-radius: 12px; overflow: hidden; display: flex; align-items: center; justify-content: center; position: relative; }
  .feed-box img { width: 100%; height: 100%; object-fit: contain; display: block; }
  .btn { border: 1px solid var(--border); background: var(--elev); color: var(--text); padding: 10px 14px; border-radius: 10px; cursor: pointer; font-weight: 600; font-size: 13px; }
  .btn:hover { border-color: var(--accent); }
  .btn.primary { background: var(--accent); color: #04131e; border-color: var(--accent); }
  .btn.danger { background: var(--red); color: #fff; border-color: var(--red); }
  .btn.active { background: #143146; border-color: var(--accent); color: #e0f2fe; }
  .row { display: flex; gap: 8px; flex-wrap: wrap; align-items: center; }
  .col { display: flex; flex-direction: column; gap: 12px; }
  label { font-size: 12px; color: var(--muted); display: block; margin-bottom: 4px; }
  input[type=range] { width: 100%; accent-color: var(--accent); }
  input[type=text], select { width: 100%; background: var(--elev); color: var(--text); border: 1px solid var(--border); border-radius: 8px; padding: 8px 10px; }
  .privacy-banner { padding: 16px; border-radius: 14px; display: flex; align-items: center; justify-content: space-between; gap: 12px; }
  .privacy-banner.on { background: #3a1418; border: 1px solid var(--red); }
  .privacy-banner.off { background: #102a3b; border: 1px solid var(--accent); }
</style>
</head>
<body>
<div class="wrap">
  <div class="header card">
    <div class="title">
      <span>Maru Cam · PC Control Hub</span>
      <span id="statusPill" class="pill">Searching tablet...</span>
    </div>
    <div class="row">
      <select id="deviceSelect" style="width:auto;min-width:210px"></select>
      <button class="btn" onclick="scanDevices()">Scan WiFi</button>
    </div>
  </div>

  <div class="col">
    <div class="card">
      <div class="feed-box" id="feedBox">
        <div id="feedPlaceholder" style="color:#94a3b8;text-align:center;padding:24px">Waiting for Android receiver...</div>
        <img id="feedImg" style="display:none" alt="Live Feed">
      </div>
      <div class="row" style="margin-top:12px;justify-content:space-between">
        <span id="metaLine" style="font-size:12px;color:#94a3b8">No device connected</span>
        <div class="row">
          <button class="btn" onclick="postAction('/api/manual-record')">Record / Stop</button>
          <button class="btn" onclick="postAction('/api/snapshot')">Snapshot</button>
        </div>
      </div>
    </div>
  </div>

  <div class="col">
    <div id="privacyCard" class="privacy-banner off">
      <div>
        <div id="privacyTitle" style="font-weight:700;font-size:16px">Camera Active</div>
        <div id="privacySub" style="font-size:12px;color:#cbd5e1">Tablet is offloading motion recordings</div>
      </div>
      <button id="privacyBtn" class="btn danger" onclick="togglePrivacy()">Turn OFF (Privacy)</button>
    </div>

    <div class="card col">
      <div style="font-weight:600">Camera Hardware</div>
      <div>
        <label>Night Vision (IR)</label>
        <div class="row" id="nightRow">
          <button class="btn" data-val="3" onclick="setControl({nightMode:3})">Auto</button>
          <button class="btn" data-val="1" onclick="setControl({nightMode:1})">On</button>
          <button class="btn" data-val="2" onclick="setControl({nightMode:2})">Off</button>
        </div>
      </div>
      <div>
        <label>Orientation / Flip</label>
        <div class="row" id="flipRow">
          <button class="btn" data-val="1" onclick="setControl({flipMode:1})">Normal</button>
          <button class="btn" data-val="2" onclick="setControl({flipMode:2})">Mirror</button>
          <button class="btn" data-val="3" onclick="setControl({flipMode:3})">Flip V</button>
          <button class="btn" data-val="4" onclick="setControl({flipMode:4})">180°</button>
        </div>
      </div>
    </div>

    <div class="card col">
      <div style="font-weight:600">Motion Offload Tuning</div>
      <div class="row">
        <button class="btn" onclick="setControl({motionThresholdPercent:1.0,pixelDelta:20})">High</button>
        <button class="btn" onclick="setControl({motionThresholdPercent:2.2,pixelDelta:26})">Medium</button>
        <button class="btn" onclick="setControl({motionThresholdPercent:5.0,pixelDelta:34})">Low</button>
      </div>
      <div>
        <label>Trigger Threshold: <span id="thrLbl">2.2%</span></label>
        <input id="thrRange" type="range" min="0.5" max="15" step="0.1" value="2.2" onchange="setControl({motionThresholdPercent:parseFloat(this.value)})">
      </div>
      <div>
        <label>Pre-Motion Buffer: <span id="preLbl">3s</span></label>
        <input id="preRange" type="range" min="0" max="6" step="1" value="3" onchange="setControl({preBufferSeconds:parseInt(this.value)})">
      </div>
      <div>
        <label>Post-Motion Tail: <span id="postLbl">8s</span></label>
        <input id="postRange" type="range" min="3" max="30" step="1" value="8" onchange="setControl({postMotionSeconds:parseInt(this.value)})">
      </div>
      <div>
        <label>Tablet Storage Cap</label>
        <div class="row" id="capRow">
          <button class="btn" data-val="2048" onclick="setControl({storageCapMb:2048})">2 GB</button>
          <button class="btn" data-val="5120" onclick="setControl({storageCapMb:5120})">5 GB</button>
          <button class="btn" data-val="10240" onclick="setControl({storageCapMb:10240})">10 GB</button>
          <button class="btn" data-val="0" onclick="setControl({storageCapMb:0})">Unlimited</button>
        </div>
      </div>
    </div>
  </div>
</div>

<script>
let devices = [];
let currentIp = "";
let currentStatus = null;

async function scanDevices() {
  const res = await fetch('/pc/devices');
  devices = await res.json();
  const sel = document.getElementById('deviceSelect');
  sel.innerHTML = '';
  if (!devices.length) {
    sel.innerHTML = '<option value="">No Maru Cam Android device found</option>';
    currentIp = '';
    updateUi(null);
    return;
  }
  devices.forEach(d => {
    const opt = document.createElement('option');
    opt.value = d.ip;
    opt.textContent = `${d.device || 'Android'} (${d.ip})`;
    sel.appendChild(opt);
  });
  if (!currentIp || !devices.some(d => d.ip === currentIp)) currentIp = devices[0].ip;
  sel.value = currentIp;
  sel.onchange = () => { currentIp = sel.value; refreshStatus(true); };
  refreshStatus(true);
}

async function refreshStatus(resetStream = false) {
  if (!currentIp) return;
  try {
    const r = await fetch(`/pc/status?ip=${encodeURIComponent(currentIp)}`);
    if (!r.ok) return;
    const st = await r.json();
    currentStatus = st;
    updateUi(st, resetStream);
  } catch (e) {}
}

function updateUi(st, resetStream = false) {
  const pill = document.getElementById('statusPill');
  const feedImg = document.getElementById('feedImg');
  const ph = document.getElementById('feedPlaceholder');
  const pCard = document.getElementById('privacyCard');
  const pTitle = document.getElementById('privacyTitle');
  const pSub = document.getElementById('privacySub');
  const pBtn = document.getElementById('privacyBtn');

  if (!st) {
    pill.textContent = 'No tablet online';
    pill.className = 'pill';
    feedImg.style.display = 'none';
    feedImg.src = '';
    ph.style.display = 'block';
    ph.textContent = 'Open Maru Cam on your Huawei MatePad or phone on this WiFi, then click Scan WiFi.';
    return;
  }

  if (st.privacyMode) {
    pill.textContent = 'PRIVACY MODE ON';
    pill.className = 'pill priv';
    pCard.className = 'privacy-banner on';
    pTitle.textContent = 'Privacy Mode ON (Camera Off)';
    pSub.textContent = 'Feed disconnected & recording paused';
    pBtn.textContent = 'Resume Camera';
    pBtn.className = 'btn primary';
    feedImg.style.display = 'none';
    feedImg.src = '';
    ph.style.display = 'block';
    ph.textContent = 'Privacy Mode is ON. Click "Resume Camera" when you leave.';
  } else {
    pill.textContent = `${st.connectionState} · ${Math.round(st.fps || 0)} FPS`;
    pill.className = 'pill live';
    pCard.className = 'privacy-banner off';
    pTitle.textContent = 'Camera Active';
    pSub.textContent = st.isRecording ? `Recording (${st.recordingDurationSec}s)...` : 'Monitoring & offloading motion clips';
    pBtn.textContent = 'Turn OFF (Privacy)';
    pBtn.className = 'btn danger';
    ph.style.display = 'none';
    feedImg.style.display = 'block';
    const targetSrc = `/pc/stream?ip=${encodeURIComponent(currentIp)}`;
    if (resetStream || !feedImg.src.includes(targetSrc)) {
      feedImg.src = `${targetSrc}&t=${Date.now()}`;
    }
  }

  const mb = ((st.totalStorageBytes || 0) / (1024 * 1024)).toFixed(1);
  document.getElementById('metaLine').textContent =
    `Camera ${st.cameraIp || '?'} · Clips today: ${st.clipsToday || 0} · Stored: ${mb} MB` +
    (st.batteryPercent != null ? ` · Bat ${st.batteryPercent}%` : '');

  const cfg = st.settings || {};
  if (cfg.motionThresholdPercent != null) {
    document.getElementById('thrRange').value = cfg.motionThresholdPercent;
    document.getElementById('thrLbl').textContent = `${cfg.motionThresholdPercent.toFixed(1)}%`;
  }
  if (cfg.preBufferSeconds != null) {
    document.getElementById('preRange').value = cfg.preBufferSeconds;
    document.getElementById('preLbl').textContent = `${cfg.preBufferSeconds}s`;
  }
  if (cfg.postMotionSeconds != null) {
    document.getElementById('postRange').value = cfg.postMotionSeconds;
    document.getElementById('postLbl').textContent = `${cfg.postMotionSeconds}s`;
  }
  highlightRow('nightRow', cfg.nightMode);
  highlightRow('flipRow', cfg.flipMode);
  highlightRow('capRow', cfg.storageCapMb);
}

function highlightRow(id, val) {
  document.querySelectorAll(`#${id} button`).forEach(b => {
    b.classList.toggle('active', String(b.dataset.val) === String(val));
  });
}

async function togglePrivacy() {
  if (!devices.length && !currentIp) return;
  const next = !(currentStatus && currentStatus.privacyMode);
  const targets = devices.length ? devices.map(d => d.ip) : [currentIp];
  let latest = null;
  for (const ip of targets) {
    try {
      const r = await fetch(`/pc/privacy?ip=${encodeURIComponent(ip)}`, {
        method: 'POST',
        headers: {'Content-Type': 'application/json'},
        body: JSON.stringify({enabled: next})
      });
      if (r.ok && ip === currentIp) latest = await r.json();
    } catch (e) {}
  }
  if (latest) {
    currentStatus = latest;
    updateUi(currentStatus, true);
  } else {
    refreshStatus(true);
  }
}

async function setControl(body) {
  if (!currentIp) return;
  const r = await fetch(`/pc/control?ip=${encodeURIComponent(currentIp)}`, {
    method: 'POST',
    headers: {'Content-Type': 'application/json'},
    body: JSON.stringify(body)
  });
  if (r.ok) {
    currentStatus = await r.json();
    updateUi(currentStatus);
  }
}

async function postAction(endpoint) {
  if (!currentIp) return;
  await fetch(`/pc/forward?ip=${encodeURIComponent(currentIp)}&path=${encodeURIComponent(endpoint)}`, {
    method: 'POST'
  });
  refreshStatus();
}

scanDevices();
setInterval(() => refreshStatus(false), 2500);
</script>
</body>
</html>
"""


class PcHubHandler(BaseHTTPRequestHandler):
    def log_message(self, fmt, *args):
        pass

    def _query(self):
        if "?" not in self.path:
            return self.path, {}
        p, q = self.path.split("?", 1)
        params = {}
        for item in q.split("&"):
            if "=" in item:
                k, v = item.split("=", 1)
                params[k] = urllib.request.unquote(v)
        return p, params

    def _send_json(self, code, obj):
        body = json.dumps(obj).encode("utf-8")
        self.send_response(code)
        self.send_header("Content-Type", "application/json; charset=utf-8")
        self.send_header("Content-Length", str(len(body)))
        self.end_headers()
        self.wfile.write(body)

    def do_GET(self):
        path, q = self._query()
        if path in ("/", "/index.html"):
            body = HTML_PAGE.encode("utf-8")
            self.send_response(200)
            self.send_header("Content-Type", "text/html; charset=utf-8")
            self.send_header("Content-Length", str(len(body)))
            self.end_headers()
            self.wfile.write(body)
            return

        if path == "/pc/devices":
            self._send_json(200, discover_receivers())
            return

        if path == "/pc/status":
            ip = q.get("ip", "")
            if not ip:
                self._send_json(400, {"error": "missing ip"})
                return
            try:
                self._send_json(200, proxy_json(ip, "GET", "/api/status"))
            except Exception as e:
                self._send_json(502, {"error": str(e)})
            return

        if path == "/pc/stream":
            ip = q.get("ip", "")
            if not ip:
                self.send_error(400)
                return
            try:
                req = urllib.request.Request(f"http://{ip}:{CONTROL_PORT}/stream.mjpg")
                with urllib.request.urlopen(req, timeout=8) as upstream:
                    self.send_response(200)
                    self.send_header("Cache-Control", "no-store")
                    self.send_header("Content-Type", upstream.headers.get("Content-Type", "multipart/x-mixed-replace; boundary=frame"))
                    self.end_headers()
                    while True:
                        chunk = upstream.read(16384)
                        if not chunk:
                            break
                        self.wfile.write(chunk)
                        self.wfile.flush()
            except Exception:
                pass
            return

        self.send_error(404)

    def do_POST(self):
        path, q = self._query()
        ip = q.get("ip", "")
        length = int(self.headers.get("Content-Length", "0") or "0")
        raw = self.rfile.read(length) if length > 0 else b""
        payload = json.loads(raw.decode("utf-8", "ignore")) if raw else {}

        try:
            if path == "/pc/privacy":
                self._send_json(200, proxy_json(ip, "POST", "/api/privacy", payload))
            elif path == "/pc/control":
                self._send_json(200, proxy_json(ip, "POST", "/api/control", payload))
            elif path == "/pc/forward":
                target = q.get("path", "/api/status")
                self._send_json(200, proxy_json(ip, "POST", target, payload))
            else:
                self._send_json(404, {"error": "not_found"})
        except Exception as e:
            self._send_json(502, {"error": str(e)})


def main():
    srv = ThreadingHTTPServer((HTTP_HOST, HTTP_PORT), PcHubHandler)
    print(f"[Maru Cam PC Hub] Open http://{HTTP_HOST}:{HTTP_PORT}/", flush=True)
    try:
        srv.serve_forever()
    except KeyboardInterrupt:
        pass
    finally:
        srv.server_close()


if __name__ == "__main__":
    main()
