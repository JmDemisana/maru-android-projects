#!/usr/bin/env python3
"""
Linklemo / XCThings Camera Battery Stress Test CLI.

Keeps the camera under maximum real-world load (continuous MJPEG video + optional
microphone audio + optional IR Night Vision LEDs + UHD mode) while logging live
battery percentage, FPS, throughput, and exact time-to-death to console & CSV.

Usage:
    py camera_stress_test.py
    py camera_stress_test.py --ip 192.168.8.178 --ir-on --audio
    py camera_stress_test.py --pause-mobile --dead-timeout 120
"""
import argparse
import csv
import json
import os
import socket
import sys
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
    """Pause/resume connected Android Surveillance Camera apps so they don't compete for the TCP slot."""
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


def stress_session(cam: dict, args: argparse.Namespace, state: dict, csv_writer, csv_file):
    """Run one active max-load streaming session until disconnected or Ctrl+C."""
    s = socket.create_connection((cam["ip"], cam["port"]), timeout=5.0)
    try:
        s.setsockopt(socket.IPPROTO_TCP, socket.TCP_NODELAY, 1)
    except OSError:
        pass

    rdr = P._FrameReader(s)
    seq = 1
    try:
        auth_pt = P.pb_field_bytes(2, cam["did"].encode()) + P.pb_field_bytes(3, cam["secret"].encode())
        s.sendall(P.build_ctrl(seq, P.CMD_LANAUTH, auth_pt))
        seq += 1

        session_key = None
        deadline = time.time() + 6.0
        while time.time() < deadline and session_key is None:
            mt, _, body = rdr.next_frame(timeout=2.0)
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

        # Push max-load settings: UHD quality + optional IR LEDs ON + video + optional audio
        if args.uhd:
            s.sendall(P.build_ctrl(seq, CMD_SETRES, P.pb_field_varint(2, 15)))
            seq += 1
        if args.ir_on:
            # Mode 2 turns IR night vision LEDs ON (highest power draw)
            s.sendall(P.build_ctrl(seq, P.CMD_NIGHT_SET, P.pb_field_varint(2, 2)))
            seq += 1

        for cmd in (2653, 2645, P.CMD_VIDEOPLAY):
            s.sendall(P.build_ctrl(seq, cmd, b""))
            seq += 1

        if args.audio:
            s.sendall(P.build_ctrl(seq, CMD_AUDIO_START, b""))
            seq += 1

        last_avseq = 0
        last_ping = 0.0
        last_media = time.time()
        win_start = time.time()
        win_frames = 0
        win_bytes = 0
        frags = []
        started = False

        while True:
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
                            if state["start_battery"] is None:
                                state["start_battery"] = bat
                            state["last_battery"] = bat

            elif mt == 6 and body:
                last_media = time.time()
                state["last_alive_ts"] = last_media
                win_bytes += len(body)
                state["total_bytes"] += len(body)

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
                                state["total_frames"] += 1
                        frags = [body]
                        started = True
                    elif started and len(frags) < 256:
                        frags.append(body)

            now = time.time()
            if now - win_start >= args.interval:
                dt = max(0.01, now - win_start)
                fps = win_frames / dt
                kbps = (win_bytes / 1024.0) / dt
                elapsed = now - state["start_ts"]
                bat_str = f"{state['last_battery']}%" if state["last_battery"] is not None else "N/A"
                stamp = datetime.now().strftime("%H:%M:%S")
                print(
                    f"[{stamp}] Elapsed {fmt_elapsed(elapsed)} | Battery: {bat_str:>4} | "
                    f"FPS: {fps:4.1f} | {kbps:6.1f} KB/s | Frames: {state['total_frames']} | "
                    f"Reconnects: {state['reconnects']}",
                    flush=True,
                )
                csv_writer.writerow([
                    datetime.now().isoformat(timespec="seconds"),
                    round(elapsed, 1),
                    state["last_battery"] if state["last_battery"] is not None else "",
                    round(fps, 2),
                    round(kbps, 2),
                    state["total_frames"],
                    state["total_bytes"],
                    state["reconnects"],
                    "ONLINE",
                ])
                csv_file.flush()
                win_start = now
                win_frames = 0
                win_bytes = 0

            if now - last_media > 7.0:
                raise RuntimeError("media stream stalled")
    finally:
        try:
            s.close()
        except OSError:
            pass


def main():
    ap = argparse.ArgumentParser(
        description="Stress test a Linklemo WiFi camera under continuous load to measure battery runtime."
    )
    ap.add_argument("--ip", help="Target camera IP (e.g. 192.168.8.178). Auto-discovers if omitted.")
    ap.add_argument("--ir-on", action="store_true", help="Force IR Night Vision LEDs ON for heavier power draw.")
    ap.add_argument("--audio", action="store_true", help="Also stream microphone audio (CMD 2614) for extra load.")
    ap.add_argument("--no-uhd", dest="uhd", action="store_false", help="Disable UHD stream mode (CMD 2612=15).")
    ap.add_argument("--interval", type=float, default=5.0, help="Telemetry log interval in seconds (default: 5).")
    ap.add_argument(
        "--dead-timeout",
        type=float,
        default=90.0,
        help="Seconds offline before declaring camera battery depleted (default: 90).",
    )
    ap.add_argument(
        "--pause-mobile",
        action="store_true",
        help="Automatically pause connected Android Surveillance Camera apps during the test and resume on exit.",
    )
    ap.add_argument("--log", help="Optional custom CSV output path.")
    args = ap.parse_args()

    extra = (args.ip,) if args.ip else ()
    print("[Stress CLI] Scanning WiFi for Linklemo cameras...", flush=True)
    cams = P.discover_cameras(extra_ips=extra, timeout=2.5)
    if args.ip:
        target = next((c for c in cams if c["ip"] == args.ip), None)
    else:
        target = cams[0] if cams else None

    if not target:
        print("[Stress CLI] No camera answered discovery on WiFi. Make sure the camera is powered on.", file=sys.stderr)
        sys.exit(1)

    if len(cams) > 1 and not args.ip:
        print("[Stress CLI] Multiple cameras found:")
        for idx, c in enumerate(cams, 1):
            print(f"  {idx}. {c['ip']} (DID {c['did']}, FW {c['fw']})")
        print(f"[Stress CLI] Defaulting to {target['ip']} (use --ip to pick a specific camera).", flush=True)

    paused_rx = []
    if args.pause_mobile:
        paused_rx = set_mobile_apps_paused(True, target["did"])
        if paused_rx:
            print(f"[Stress CLI] Paused mobile receiver(s) for {target['did']}: {', '.join(paused_rx)}", flush=True)
            time.sleep(0.8)

    log_dir = Path.home() / "Documents" / "SurveillanceStressLogs"
    log_dir.mkdir(parents=True, exist_ok=True)
    stamp = datetime.now().strftime("%Y%m%d_%H%M%S")
    csv_path = Path(args.log) if args.log else (log_dir / f"stress_{target['did'][-6:]}_{stamp}.csv")

    load_profile = ["MJPEG Video"]
    if args.uhd:
        load_profile.append("UHD")
    if args.audio:
        load_profile.append("Audio Mic")
    if args.ir_on:
        load_profile.append("IR LEDs ON")

    print("=" * 72)
    print(f" Target Camera : {target['ip']} (DID: {target['did']}, FW: {target['fw']})")
    print(f" Load Profile  : {' + '.join(load_profile)}")
    print(f" Dead Timeout  : {int(args.dead_timeout)}s unreachable")
    print(f" CSV Log File  : {csv_path}")
    print(" Press Ctrl+C anytime to stop early and print summary.")
    print("=" * 72, flush=True)

    now = time.time()
    state = {
        "start_ts": now,
        "last_alive_ts": now,
        "start_battery": None,
        "last_battery": None,
        "total_frames": 0,
        "total_bytes": 0,
        "reconnects": 0,
    }

    stop_reason = "User interrupted (Ctrl+C)"
    try:
        with csv_path.open("w", newline="", encoding="utf-8") as f:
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
            while True:
                try:
                    stress_session(target, args, state, writer, f)
                except KeyboardInterrupt:
                    raise
                except Exception as e:
                    offline_for = time.time() - state["last_alive_ts"]
                    if offline_for >= args.dead_timeout:
                        stop_reason = f"Camera unreachable for {int(offline_for)}s (battery likely depleted)"
                        writer.writerow([
                            datetime.now().isoformat(timespec="seconds"),
                            round(time.time() - state["start_ts"], 1),
                            state["last_battery"] if state["last_battery"] is not None else "",
                            0,
                            0,
                            state["total_frames"],
                            state["total_bytes"],
                            state["reconnects"],
                            "OFFLINE_DEAD",
                        ])
                        f.flush()
                        break
                    state["reconnects"] += 1
                    print(
                        f"[{datetime.now().strftime('%H:%M:%S')}] Reconnecting ({e}) | "
                        f"offline {int(offline_for)}s / {int(args.dead_timeout)}s...",
                        flush=True,
                    )
                    # Refresh secret/IP via discovery if needed
                    refreshed = P.discover_cameras(extra_ips=(target["ip"],), timeout=1.6)
                    for c in refreshed:
                        if c["did"] == target["did"]:
                            target = c
                            break
                    time.sleep(2.0)
    except KeyboardInterrupt:
        pass
    finally:
        if paused_rx:
            set_mobile_apps_paused(False, target["did"])
            print(f"[Stress CLI] Resumed mobile receiver(s): {', '.join(paused_rx)}", flush=True)

    total_runtime = state["last_alive_ts"] - state["start_ts"]
    total_mb = state["total_bytes"] / (1024.0 * 1024.0)
    print("\n" + "=" * 72)
    print(" BATTERY STRESS TEST SUMMARY")
    print("=" * 72)
    print(f" Stop Reason   : {stop_reason}")
    print(f" Active Runtime: {fmt_elapsed(total_runtime)} ({total_runtime / 60.0:.1f} min)")
    print(f" Start Battery : {state['start_battery']}%" if state["start_battery"] is not None else " Start Battery : N/A")
    print(f" Final Battery : {state['last_battery']}%" if state["last_battery"] is not None else " Final Battery : N/A")
    print(f" Total Frames  : {state['total_frames']:,}")
    print(f" Total Data    : {total_mb:.1f} MB")
    print(f" Reconnects    : {state['reconnects']}")
    print(f" CSV Log Saved : {csv_path}")
    print("=" * 72)


if __name__ == "__main__":
    main()
