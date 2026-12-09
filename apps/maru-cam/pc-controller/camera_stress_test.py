#!/usr/bin/env python3
"""
Linklemo / XCThings Camera Battery Stress Test CLI (Single or All Cameras).

Keeps every discovered camera under maximum real-world load (continuous MJPEG video +
optional microphone audio + optional IR Night Vision LEDs + UHD mode) while logging
live battery percentage, FPS, throughput, and exact time-to-death to console & CSV.

Usage:
    py camera_stress_test.py --all --ir-on --audio --pause-mobile
    py camera_stress_test.py --ip 192.168.8.178 --ir-on
"""
import argparse
import csv
import json
import socket
import sys
import threading
import time
import urllib.request
from datetime import datetime
from pathlib import Path

HERE = Path(__file__).resolve().parent
sys.path.insert(0, str(HERE))
import pprpc_client as P

CMD_SETRES = 2612
CMD_AUDIO_START = 2614
ANDROID_PORT = 20191
DISCOVERY_MAGIC = b"MARUCAM_WHOIS"


def fmt_elapsed(seconds: float) -> str:
    s = max(0, int(seconds))
    h, rem = divmod(s, 3600)
    m, sec = divmod(rem, 60)
    return f"{h:02d}:{m:02d}:{sec:02d}"


def set_mobile_apps_paused(paused: bool, camera_did: str | None = None) -> list[str]:
    """Pause/resume connected Android Surveillance Camera apps so they don't compete for TCP slots."""
    local_ip = P._local_ipv4()
    parts = local_ip.split(".")
    subnet = ".".join(parts[:3]) if len(parts) == 4 else "192.168.8"

    s = socket.socket(socket.AF_INET, socket.SOCK_DGRAM)
    s.setsockopt(socket.SOL_SOCKET, socket.SO_BROADCAST, 1)
    s.settimeout(0.2)
    ips = set()
    try:
        for dst in ("255.255.255.255", f"{subnet}.255"):
            try:
                s.sendto(DISCOVERY_MAGIC, (dst, ANDROID_PORT))
            except OSError:
                pass
        for host in range(1, 255):
            try:
                s.sendto(DISCOVERY_MAGIC, (f"{subnet}.{host}", ANDROID_PORT))
            except OSError:
                pass
        end = time.time() + 1.0
        while time.time() < end:
            try:
                data, addr = s.recvfrom(4096)
                if b"maru-cam" in data:
                    ips.add(addr[0])
            except socket.timeout:
                continue
            except OSError:
                continue
    finally:
        s.close()

    affected = []
    payload = {"enabled": paused}
    if camera_did:
        payload["cameraDid"] = camera_did
    raw = json.dumps(payload).encode("utf-8")
    for ip in sorted(ips):
        try:
            req = urllib.request.Request(
                f"http://{ip}:{ANDROID_PORT}/api/privacy",
                data=raw,
                headers={"Content-Type": "application/json"},
                method="POST",
            )
            urllib.request.urlopen(req, timeout=2.5).read()
            affected.append(ip)
        except Exception:
            pass
    return affected


class CameraStressWorker(threading.Thread):
    def __init__(self, label: str, cam: dict, args: argparse.Namespace, csv_path: Path, stop_evt: threading.Event):
        super().__init__(daemon=True)
        self.label = label
        self.cam = dict(cam)
        self.args = args
        self.csv_path = csv_path
        self.stop_evt = stop_evt
        self.lock = threading.Lock()

        now = time.time()
        self.start_ts = now
        self.last_alive_ts = now
        self.start_battery = None
        self.last_battery = None
        self.fps = 0.0
        self.kbps = 0.0
        self.total_frames = 0
        self.total_bytes = 0
        self.reconnects = 0
        self.status = "STARTING"
        self.dead = False
        self.stop_reason = "User interrupted (Ctrl+C)"

    def snapshot(self) -> dict:
        with self.lock:
            return {
                "label": self.label,
                "ip": self.cam["ip"],
                "did": self.cam["did"],
                "runtime": self.last_alive_ts - self.start_ts,
                "start_battery": self.start_battery,
                "last_battery": self.last_battery,
                "fps": self.fps,
                "kbps": self.kbps,
                "total_frames": self.total_frames,
                "total_bytes": self.total_bytes,
                "reconnects": self.reconnects,
                "status": self.status,
                "dead": self.dead,
                "stop_reason": self.stop_reason,
                "csv_path": str(self.csv_path),
            }

    def run(self):
        with self.csv_path.open("w", newline="", encoding="utf-8") as f:
            writer = csv.writer(f)
            writer.writerow([
                "timestamp",
                "elapsed_sec",
                "battery_pct",
                "fps",
                "kbps",
                "total_frames",
                "total_bytes",
                "reconnects",
                "status",
            ])
            while not self.stop_evt.is_set():
                try:
                    self._run_session(writer, f)
                except Exception as e:
                    if self.stop_evt.is_set():
                        break
                    offline_for = time.time() - self.last_alive_ts
                    if self.args.dead_timeout > 0 and offline_for >= self.args.dead_timeout:
                        with self.lock:
                            self.dead = True
                            self.status = "DEAD"
                            self.fps = 0.0
                            self.kbps = 0.0
                            self.stop_reason = f"Unreachable for {int(offline_for)}s (battery depleted)"
                        writer.writerow([
                            datetime.now().isoformat(timespec="seconds"),
                            round(time.time() - self.start_ts, 1),
                            self.last_battery if self.last_battery is not None else "",
                            0,
                            0,
                            self.total_frames,
                            self.total_bytes,
                            self.reconnects,
                            "OFFLINE_DEAD",
                        ])
                        f.flush()
                        break
                    with self.lock:
                        self.reconnects += 1
                        self.fps = 0.0
                        self.kbps = 0.0
                        if self.args.dead_timeout > 0:
                            self.status = f"RECONNECT ({int(offline_for)}s/{int(self.args.dead_timeout)}s: {e})"
                        else:
                            self.status = f"RECONNECTING (offline {int(offline_for)}s: {e})"
                    refreshed = P.discover_cameras(extra_ips=(self.cam["ip"],), timeout=1.5)
                    for c in refreshed:
                        if c["did"] == self.cam["did"]:
                            self.cam = c
                            break
                    self.stop_evt.wait(2.0)

    def _run_session(self, writer, csv_file):
        s = socket.create_connection((self.cam["ip"], self.cam["port"]), timeout=5.0)
        try:
            s.setsockopt(socket.IPPROTO_TCP, socket.TCP_NODELAY, 1)
        except OSError:
            pass

        rdr = P._FrameReader(s)
        seq = 1
        try:
            auth_pt = (
                P.pb_field_bytes(2, self.cam["did"].encode())
                + P.pb_field_bytes(3, self.cam["secret"].encode())
            )
            s.sendall(P.build_ctrl(seq, P.CMD_LANAUTH, auth_pt))
            seq += 1

            session_key = None
            deadline = time.time() + 6.0
            while time.time() < deadline and session_key is None and not self.stop_evt.is_set():
                mt, _, body = rdr.next_frame(timeout=1.5)
                if mt == 4:
                    cmd, rseq, rpc, ct = P.parse_ctrl_exhdr(body)
                    if cmd == P.CMD_LANAUTH:
                        pt = P.ctrl_decrypt(cmd, rseq, rpc, ct)
                        if pt:
                            f = P.pb_parse(pt)
                            if 1 in f and isinstance(f[1][0], bytes):
                                session_key = f[1][0]
            if not session_key:
                raise RuntimeError("LanAuth rejected")

            s.sendall(P.build_ctrl(seq, P.CMD_HELLO, P.pb_field_varint(1, 1)))
            seq += 1

            if self.args.uhd:
                s.sendall(P.build_ctrl(seq, CMD_SETRES, P.pb_field_varint(2, 15)))
                seq += 1
            if self.args.ir_on:
                s.sendall(P.build_ctrl(seq, P.CMD_NIGHT_SET, P.pb_field_varint(2, 2)))
                seq += 1

            for cmd in (2653, 2645, P.CMD_VIDEOPLAY):
                s.sendall(P.build_ctrl(seq, cmd, b""))
                seq += 1

            if self.args.audio:
                s.sendall(P.build_ctrl(seq, CMD_AUDIO_START, b""))
                seq += 1

            with self.lock:
                self.status = "ONLINE"

            last_avseq = 0
            last_ping = 0.0
            last_media = time.time()
            win_start = time.time()
            win_frames = 0
            win_bytes = 0
            frags = []
            started = False

            while not self.stop_evt.is_set():
                now = time.time()
                if now - last_ping >= 0.25:
                    ping_pt = P.pb_field_varint(1, int(now * 1000)) + P.pb_field_varint(4, last_avseq)
                    s.sendall(P.build_ctrl(seq, P.CMD_PING, ping_pt))
                    seq += 1
                    last_ping = now

                try:
                    mt, _, body = rdr.next_frame(timeout=0.3)
                except TimeoutError:
                    mt, body = None, None

                if mt == 4 and body:
                    cmd, rseq, rpc, ct = P.parse_ctrl_exhdr(body)
                    if rpc == 0:
                        if cmd == P.CMD_PING:
                            pt = P.ctrl_decrypt(cmd, rseq, rpc, ct)
                            echo = P.pb_parse(pt).get(1, [0])[0] if pt else 0
                            pong = (
                                P.pb_field_varint(1, echo)
                                + P.pb_field_varint(2, P.HB_CONST)
                                + P.pb_field_varint(3, int(time.time() * 1000))
                            )
                            s.sendall(P.build_ctrl(rseq, P.CMD_PING, pong, flag=0x0D))
                        elif cmd == P.CMD_HELLO:
                            s.sendall(P.build_ctrl(rseq, P.CMD_HELLO, P.pb_field_varint(1, 1), flag=0x0D))
                    if cmd == P.CMD_STATUS and ct and len(ct) % 16 == 0:
                        pt = P.ctrl_decrypt(cmd, rseq, rpc, ct)
                        if pt:
                            st = P.decode_status_2780(pt)
                            if st and st.get("battery") is not None:
                                bat = st["battery"]
                                with self.lock:
                                    if self.start_battery is None:
                                        self.start_battery = bat
                                    self.last_battery = bat

                elif mt == 6 and body:
                    last_media = time.time()
                    win_bytes += len(body)
                    with self.lock:
                        self.last_alive_ts = last_media
                        self.total_bytes += len(body)
                        self.status = "ONLINE"

                    subtype = body[0] & 0x7F
                    is_start = bool(body[0] & 0x80)
                    if subtype == 4:
                        if is_start:
                            try:
                                _, _, last_avseq, _, _, _ = P.parse_media_exhdr(body)
                            except ValueError:
                                pass
                            if started and frags:
                                jpg = P.decrypt_media_frame(frags, session_key)
                                if jpg:
                                    win_frames += 1
                                    with self.lock:
                                        self.total_frames += 1
                            frags = [body]
                            started = True
                        elif started and len(frags) < 256:
                            frags.append(body)

                now = time.time()
                if now - win_start >= self.args.interval:
                    dt = max(0.01, now - win_start)
                    fps = win_frames / dt
                    kbps = (win_bytes / 1024.0) / dt
                    elapsed = now - self.start_ts
                    with self.lock:
                        self.fps = fps
                        self.kbps = kbps
                        bat = self.last_battery
                        tf = self.total_frames
                        tb = self.total_bytes
                        rc = self.reconnects
                    writer.writerow([
                        datetime.now().isoformat(timespec="seconds"),
                        round(elapsed, 1),
                        bat if bat is not None else "",
                        round(fps, 2),
                        round(kbps, 2),
                        tf,
                        tb,
                        rc,
                        "ONLINE",
                    ])
                    csv_file.flush()
                    win_start = now
                    win_frames = 0
                    win_bytes = 0

                if now - last_media > 7.0:
                    raise RuntimeError("media stalled")
        finally:
            try:
                s.close()
            except OSError:
                pass


def main():
    ap = argparse.ArgumentParser(
        description="Stress test Linklemo WiFi camera(s) under continuous max load to measure battery runtime."
    )
    ap.add_argument("--ip", help="Target a single camera IP (e.g. 192.168.8.178).")
    ap.add_argument("--all", action="store_true", help="Stress test EVERY camera discovered on WiFi simultaneously.")
    ap.add_argument("--ir-on", action="store_true", help="Force IR Night Vision LEDs ON for heavier power draw.")
    ap.add_argument("--audio", action="store_true", help="Also stream microphone audio (CMD 2614) for extra load.")
    ap.add_argument("--no-uhd", dest="uhd", action="store_false", help="Disable UHD stream mode (CMD 2612=15).")
    ap.add_argument("--interval", type=float, default=5.0, help="Telemetry log interval in seconds (default: 5).")
    ap.add_argument(
        "--dead-timeout",
        type=float,
        default=0.0,
        help="Seconds offline before stopping (0 = run nonstop until window is closed; default: 0).",
    )
    ap.add_argument(
        "--pause-mobile",
        action="store_true",
        help="Pause connected Android Surveillance Camera apps during the test and resume on exit.",
    )
    args = ap.parse_args()

    paused_rx = []
    if args.pause_mobile:
        print("[Stress CLI] Pausing connected Android Surveillance Camera apps...", flush=True)
        paused_rx = set_mobile_apps_paused(True, None)
        if paused_rx:
            print(f"[Stress CLI] Paused mobile app(s): {', '.join(paused_rx)}", flush=True)
            time.sleep(1.0)

    extra = (args.ip,) if args.ip else ()
    print("[Feed CLI] Scanning WiFi for Linklemo cameras...", flush=True)
    targets = []
    try:
        while not targets:
            cams = P.discover_cameras(extra_ips=extra, timeout=2.8)
            if args.ip:
                targets = [c for c in cams if c["ip"] == args.ip]
            elif args.all:
                targets = cams
            else:
                targets = cams[:1]
            if not targets:
                if args.dead_timeout > 0:
                    if paused_rx:
                        set_mobile_apps_paused(False, None)
                    print("[Feed CLI] No cameras answered on WiFi. Make sure your camera(s) are powered on.", file=sys.stderr)
                    sys.exit(1)
                print(f"[{datetime.now().strftime('%H:%M:%S')}] Waiting for any camera on WiFi... (retrying in 5s)", flush=True)
                time.sleep(5.0)
    except KeyboardInterrupt:
        if paused_rx:
            set_mobile_apps_paused(False, None)
        sys.exit(0)

    log_dir = Path.home() / "Documents" / "SurveillanceStressLogs"
    log_dir.mkdir(parents=True, exist_ok=True)
    stamp = datetime.now().strftime("%Y%m%d_%H%M%S")

    load_profile = ["MJPEG Video"]
    if args.uhd:
        load_profile.append("UHD")
    if args.audio:
        load_profile.append("Audio Mic")
    if args.ir_on:
        load_profile.append("IR LEDs ON")

    mode_str = "NONSTOP (runs until window is closed)" if args.dead_timeout <= 0 else f"Stop after {int(args.dead_timeout)}s offline"
    print("=" * 84)
    print(f" Found {len(targets)} camera(s):")
    for idx, c in enumerate(targets, 1):
        print(f"   Camera {idx}: {c['ip']} (DID: {c['did']}, FW: {c['fw']})")
    print(f" Load Profile : {' + '.join(load_profile)}")
    print(f" Run Mode     : {mode_str}")
    print(f" Logs Folder  : {log_dir}")
    print(" Close the window or press Ctrl+C anytime to stop and print the summary.")
    print("=" * 84, flush=True)

    stop_evt = threading.Event()
    workers = []
    known_dids = set()
    for idx, c in enumerate(targets, 1):
        csv_path = log_dir / f"stress_cam{idx}_{c['did'][-6:]}_{stamp}.csv"
        w = CameraStressWorker(f"Camera {idx}", c, args, csv_path, stop_evt)
        w.start()
        workers.append(w)
        known_dids.add(c["did"])

    last_rescan = time.time()
    try:
        while not stop_evt.is_set():
            time.sleep(args.interval)
            # Periodically detect newly powered-on cameras when running --all nonstop
            if args.all and time.time() - last_rescan >= 30.0:
                last_rescan = time.time()
                for c in P.discover_cameras(extra_ips=extra, timeout=1.6):
                    if c["did"] not in known_dids:
                        idx = len(workers) + 1
                        csv_path = log_dir / f"stress_cam{idx}_{c['did'][-6:]}_{stamp}.csv"
                        w = CameraStressWorker(f"Camera {idx}", c, args, csv_path, stop_evt)
                        w.start()
                        workers.append(w)
                        known_dids.add(c["did"])
                        print(f"[{datetime.now().strftime('%H:%M:%S')}] New camera detected: Camera {idx} ({c['ip']} / {c['did']})", flush=True)

            now_str = datetime.now().strftime("%H:%M:%S")
            all_dead = True
            for w in workers:
                st = w.snapshot()
                if not st["dead"]:
                    all_dead = False
                bat_str = f"{st['last_battery']}%" if st["last_battery"] is not None else " N/A"
                print(
                    f"[{now_str}] {st['label']} ({st['ip']}) | {fmt_elapsed(st['runtime'])} | "
                    f"BAT: {bat_str:>4} | {st['fps']:4.1f} FPS | {st['kbps']:6.1f} KB/s | "
                    f"Frames: {st['total_frames']:6d} | {st['status']}",
                    flush=True,
                )
            if len(workers) > 1:
                print("-" * 84, flush=True)
            if args.dead_timeout > 0 and all_dead:
                break
    except KeyboardInterrupt:
        print("\n[Stress CLI] Stopping stress test...", flush=True)
    finally:
        stop_evt.set()
        for w in workers:
            w.join(timeout=3.0)
        if paused_rx:
            set_mobile_apps_paused(False, None)
            print(f"[Stress CLI] Resumed mobile app(s): {', '.join(paused_rx)}", flush=True)

    print("\n" + "=" * 84)
    print(" BATTERY STRESS TEST FINAL SUMMARY")
    print("=" * 84)
    for w in workers:
        st = w.snapshot()
        mb = st["total_bytes"] / (1024.0 * 1024.0)
        sb = f"{st['start_battery']}%" if st["start_battery"] is not None else "N/A"
        fb = f"{st['last_battery']}%" if st["last_battery"] is not None else "N/A"
        print(f" {st['label']} ({st['ip']} / {st['did']})")
        print(f"   Status        : {st['stop_reason']}")
        print(f"   Active Runtime: {fmt_elapsed(st['runtime'])} ({st['runtime'] / 60.0:.1f} min)")
        print(f"   Battery       : {sb} -> {fb}")
        print(f"   Total Frames  : {st['total_frames']:,} ({mb:.1f} MB) | Reconnects: {st['reconnects']}")
        print(f"   CSV Log       : {st['csv_path']}")
    print("=" * 84)


if __name__ == "__main__":
    main()
