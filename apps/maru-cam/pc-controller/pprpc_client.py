#!/usr/bin/env python3
"""
Self-contained local Linklemo / XCThings PPRPC discovery & multi-camera client
for the Maru Cam PC Control Hub. Uses `cryptography` (or PyCryptodome) for fast AES-256-CBC.
"""
import gzip
import hashlib
import json
import socket
import struct
import threading
import time

PORT = 20190
UDP_PREFIX = b"\x51\x70"
DEFAULT_PREKEY = b"A2r0i1m1a2M0a1x6toriQue"
HB_CONST = 18446744073709551586

CMD_HELLO = 106
CMD_PING = 107
CMD_DEVINFO = 2600
CMD_VIDEOPLAY = 2610
CMD_FLIP_SET = 2613
CMD_NIGHT_SET = 2635
CMD_LANAUTH = 2650
CMD_STATUS = 2780

MAX_FRAME_BYTES = 8 * 1024 * 1024

try:
    from cryptography.hazmat.primitives.ciphers import Cipher, algorithms, modes

    def aes_cbc_encrypt(key: bytes, iv: bytes, data: bytes) -> bytes:
        enc = Cipher(algorithms.AES(key), modes.CBC(iv)).encryptor()
        return enc.update(data) + enc.finalize()

    def aes_cbc_decrypt(key: bytes, iv: bytes, data: bytes) -> bytes:
        dec = Cipher(algorithms.AES(key), modes.CBC(iv)).decryptor()
        return dec.update(data) + dec.finalize()

except ImportError:
    from Crypto.Cipher import AES as _AES

    def aes_cbc_encrypt(key: bytes, iv: bytes, data: bytes) -> bytes:
        return _AES.new(key, _AES.MODE_CBC, iv).encrypt(data)

    def aes_cbc_decrypt(key: bytes, iv: bytes, data: bytes) -> bytes:
        return _AES.new(key, _AES.MODE_CBC, iv).decrypt(data)


def enc_varint(n: int) -> bytes:
    out = bytearray()
    n &= (1 << 64) - 1
    while True:
        b = n & 0x7F
        n >>= 7
        out.append(b | (0x80 if n else 0))
        if not n:
            return bytes(out)


def dec_varint(buf: bytes, i: int):
    shift = 0
    val = 0
    n = len(buf)
    while i < n and shift < 70:
        x = buf[i]
        i += 1
        val |= (x & 0x7F) << shift
        if not (x & 0x80):
            return val, i
        shift += 7
    raise ValueError("truncated varint")


def pb_field_bytes(field: int, data: bytes) -> bytes:
    return enc_varint((field << 3) | 2) + enc_varint(len(data)) + data


def pb_field_varint(field: int, value: int) -> bytes:
    return enc_varint(field << 3) + enc_varint(value)


def pb_parse(buf: bytes) -> dict:
    out = {}
    i = 0
    n = len(buf)
    while i < n:
        try:
            tag, i = dec_varint(buf, i)
        except ValueError:
            break
        f, wt = tag >> 3, tag & 7
        try:
            if wt == 0:
                v, i = dec_varint(buf, i)
            elif wt == 2:
                ln, i = dec_varint(buf, i)
                if i + ln > n:
                    break
                v = buf[i : i + ln]
                i += ln
            elif wt == 5:
                if i + 4 > n:
                    break
                v = struct.unpack("<I", buf[i : i + 4])[0]
                i += 4
            elif wt == 1:
                if i + 8 > n:
                    break
                v = struct.unpack("<Q", buf[i : i + 8])[0]
                i += 8
            else:
                break
        except Exception:
            break
        out.setdefault(f, []).append(v)
    return out


def ctrl_key(cmd: int, seq: int, rpc: int, prekey: bytes = DEFAULT_PREKEY) -> bytes:
    raw = b"%s,ID:%d-SEQ:%d-RPC:%d" % (prekey, cmd, seq, rpc)
    return hashlib.md5(raw).hexdigest().encode("ascii")


def ctrl_encrypt(cmd: int, seq: int, rpc: int, plaintext: bytes) -> bytes:
    if not plaintext:
        return b""
    key = ctrl_key(cmd, seq, rpc)
    pad = 16 - (len(plaintext) % 16)
    return aes_cbc_encrypt(key, key[:16], plaintext + bytes([pad]) * pad)


def ctrl_decrypt(cmd: int, seq: int, rpc: int, ct: bytes):
    if not ct or len(ct) % 16:
        return None
    key = ctrl_key(cmd, seq, rpc)
    pt = aes_cbc_decrypt(key, key[:16], ct)
    pad = pt[-1]
    if 1 <= pad <= 16 and pt.endswith(bytes([pad]) * pad):
        return pt[:-pad]
    return None


def build_ctrl(seq: int, cmd: int, plaintext: bytes = b"", flag: int = 0x0C) -> bytes:
    rpc = flag & 3
    payload = ctrl_encrypt(cmd, seq, rpc, plaintext)
    exhdr = enc_varint(seq) + enc_varint(cmd) + bytes([flag])
    if rpc == 1:
        exhdr += enc_varint(0)
    body = exhdr + payload
    return bytes([0x48]) + enc_varint(len(body)) + body


def parse_ctrl_exhdr(body: bytes):
    seq, p = dec_varint(body, 0)
    cmd, p = dec_varint(body, p)
    flag = body[p]
    p += 1
    rpc = flag & 3
    if rpc == 1:
        _, p = dec_varint(body, p)
    return cmd, seq, rpc, body[p:]


def parse_media_exhdr(body: bytes):
    if len(body) < 2:
        raise ValueError("truncated MEDIA header")
    flag = body[0] >> 7
    p = 2
    vals = []
    for _ in range(5):
        v, p = dec_varint(body, p)
        vals.append(v)
    if p + 2 > len(body):
        raise ValueError("truncated MEDIA fragment marker")
    p += 2
    return flag, vals[0], vals[1], vals[2], vals[3], body[p:]


def decrypt_media_frame(frags: list, session_key: bytes):
    blob = bytearray()
    for body in frags:
        _, avch, avseq, tt, enclen, data = parse_media_exhdr(body)
        if enclen > 0:
            raw = b"%s,AVSeq:%d-TT:%d-AVChannel:%d" % (session_key, avseq, tt, avch)
            key = hashlib.md5(raw).hexdigest().encode("ascii")
            n = min(enclen - (enclen % 16), len(data) - (len(data) % 16))
            if n > 0:
                blob.extend(aes_cbc_decrypt(key, key[16:32], data[:n]))
            if n < len(data):
                blob.extend(data[n:])
        else:
            blob.extend(data)
    soi = blob.find(b"\xff\xd8")
    if soi < 0:
        return None
    eoi = blob.find(b"\xff\xd9", soi + 2)
    if eoi < 0:
        return None
    return bytes(blob[soi : eoi + 2])


def decode_status_2780(pt: bytes):
    f = pb_parse(pt)
    inner = f.get(1, [None])[0]
    if not isinstance(inner, bytes):
        return None
    o = pb_parse(inner)
    nested = o.get(4, [None])[0]
    battery = None
    if isinstance(nested, bytes):
        nf = pb_parse(nested)
        flags = nf.get(2, [None])[0]
        if isinstance(flags, bytes) and len(flags) >= 2:
            battery = flags[1]
    return {"battery": battery}


def _local_ipv4() -> str:
    s = socket.socket(socket.AF_INET, socket.SOCK_DGRAM)
    try:
        s.connect(("192.168.8.1", 80))
        return s.getsockname()[0]
    except Exception:
        try:
            s.connect(("8.8.8.8", 80))
            return s.getsockname()[0]
        except Exception:
            return "192.168.8.149"
    finally:
        s.close()


def discover_cameras(extra_ips=(), timeout: float = 2.4) -> list:
    """Broadcast + /24 unicast sweep on UDP 20190 so every Linklemo camera answers."""
    pkt = UDP_PREFIX + b"\x48\x04\x01\xa8\x14\x0c"
    local_ip = _local_ipv4()
    parts = local_ip.split(".")
    subnet = ".".join(parts[:3]) if len(parts) == 4 else "192.168.8"
    my_last = int(parts[3]) if len(parts) == 4 and parts[3].isdigit() else -1

    s = socket.socket(socket.AF_INET, socket.SOCK_DGRAM)
    s.setsockopt(socket.SOL_SOCKET, socket.SO_REUSEADDR, 1)
    s.setsockopt(socket.SOL_SOCKET, socket.SO_BROADCAST, 1)
    s.bind(("", 0))
    s.settimeout(0.2)

    found = {}
    try:
        for rnd in range(2):
            for dst in ("255.255.255.255", f"{subnet}.255", *extra_ips):
                if not dst:
                    continue
                try:
                    s.sendto(pkt, (dst, PORT))
                except OSError:
                    pass
            if rnd == 0:
                for i in range(1, 255):
                    if i == my_last:
                        continue
                    try:
                        s.sendto(pkt, (f"{subnet}.{i}", PORT))
                    except OSError:
                        pass
            end = time.time() + (timeout / 2.0)
            while time.time() < end:
                try:
                    data, addr = s.recvfrom(65535)
                except socket.timeout:
                    continue
                except OSError:
                    break
                if len(data) < 6 or data[:2] != UDP_PREFIX or (data[2] >> 4) != 4:
                    continue
                try:
                    ln, idx = dec_varint(data, 3)
                    cmd, seq, rpc, ct = parse_ctrl_exhdr(data[idx : idx + ln])
                    pt = ctrl_decrypt(cmd, seq, rpc, ct)
                    if not pt:
                        continue
                    f = pb_parse(pt)

                    def _s(k):
                        v = f.get(k, [None])[0]
                        return v.decode("utf-8", "replace") if isinstance(v, bytes) else ""

                    did = _s(1)
                    secret = _s(8)
                    if not did or not secret:
                        continue
                    skill = None
                    if 9 in f and isinstance(f[9][0], bytes) and f[9][0][:2] == b"\x1f\x8b":
                        try:
                            skill = json.loads(gzip.decompress(f[9][0]))
                        except Exception:
                            skill = None
                    found[did] = {
                        "did": did,
                        "ip": addr[0],
                        "port": f.get(4, [PORT])[0],
                        "fw": _s(5),
                        "secret": secret,
                        "skill": skill,
                    }
                except Exception:
                    continue
    finally:
        s.close()

    return sorted(found.values(), key=lambda c: c["ip"])


class _FrameReader:
    def __init__(self, sock: socket.socket):
        self.s = sock
        self.buf = bytearray()

    def _fill(self, timeout: float):
        self.s.settimeout(timeout)
        chunk = self.s.recv(65536)
        if not chunk:
            raise EOFError("camera closed connection")
        self.buf.extend(chunk)
        if len(self.buf) > 24 * 1024 * 1024:
            self.buf.clear()
            raise ValueError("stream buffer overflow")

    def next_frame(self, timeout: float = 0.35):
        deadline = time.time() + timeout
        while True:
            while self.buf and ((self.buf[0] >> 4) & 0xF) not in (2, 3, 4, 5, 6, 7, 8):
                del self.buf[0]
            if len(self.buf) >= 2:
                try:
                    remain, hdr_end = dec_varint(self.buf, 1)
                except ValueError:
                    remain = None
                if remain is not None:
                    if remain <= 0 or remain > MAX_FRAME_BYTES:
                        del self.buf[0]
                        continue
                    if len(self.buf) >= hdr_end + remain:
                        ctrl = self.buf[0]
                        body = bytes(self.buf[hdr_end : hdr_end + remain])
                        del self.buf[: hdr_end + remain]
                        return (ctrl >> 4) & 0xF, ctrl & 0xF, body
            left = deadline - time.time()
            if left <= 0:
                raise TimeoutError()
            try:
                self._fill(min(left, 0.35))
            except socket.timeout:
                if time.time() >= deadline:
                    raise TimeoutError()


class CameraStreamWorker:
    """Manages one Linklemo camera's direct PPRPC session, keepalives, and controls."""

    def __init__(self, did: str, ip: str, secret: str, fw: str = "", port: int = PORT):
        self.did = did
        self.ip = ip
        self.secret = secret
        self.fw = fw
        self.port = port

        self.cond = threading.Condition()
        self.sock_lock = threading.Lock()
        self.send_lock = threading.Lock()
        self.sock = None
        self.seq_num = 1

        self.clients = 0
        self.privacy_mode = False
        self.stop_flag = False
        self.connected = False
        self.error = ""
        self.battery = None
        self.fps = 0.0
        self.jpeg = None
        self.frame_seq = 0
        self.night_mode = 3
        self.flip_mode = 1
        self._pending_cmds = []

        self._thread = threading.Thread(target=self._run, daemon=True)
        self._thread.start()

    def update_info(self, ip: str, secret: str, fw: str = ""):
        self.ip = ip
        self.secret = secret
        if fw:
            self.fw = fw

    def set_privacy(self, enabled: bool):
        with self.cond:
            self.privacy_mode = enabled
            if enabled:
                self.jpeg = None
                self.fps = 0.0
                self.connected = False
            self.cond.notify_all()
        if enabled:
            self._close_socket()

    def acquire(self):
        with self.cond:
            self.clients += 1
            self.cond.notify_all()

    def release(self):
        should_close = False
        with self.cond:
            self.clients = max(0, self.clients - 1)
            if self.clients == 0 and not self._pending_cmds:
                should_close = True
            self.cond.notify_all()
        if should_close:
            self._close_socket()

    def wait_next(self, last_seq: int, timeout: float = 4.0):
        with self.cond:
            if self.frame_seq == last_seq and not self.privacy_mode and not self.stop_flag:
                self.cond.wait(timeout)
            if self.privacy_mode or self.stop_flag:
                return None, last_seq
            if self.frame_seq != last_seq:
                return self.jpeg, self.frame_seq
            return None, last_seq

    def send_control(self, cmd: int, value: int):
        if cmd == CMD_NIGHT_SET:
            self.night_mode = value
        elif cmd == CMD_FLIP_SET:
            self.flip_mode = value
        payload = pb_field_varint(2, value)
        with self.send_lock:
            s = self.sock
            if s is not None and self.connected and not self.privacy_mode:
                try:
                    self.seq_num += 1
                    s.sendall(build_ctrl(self.seq_num, cmd, payload))
                    return True
                except OSError:
                    pass
        # Queue so it applies immediately when session connects
        with self.cond:
            self._pending_cmds.append((cmd, payload))
            self.cond.notify_all()
        return True

    def stop(self):
        with self.cond:
            self.stop_flag = True
            self.cond.notify_all()
        self._close_socket()

    def _close_socket(self):
        with self.sock_lock:
            s = self.sock
            self.sock = None
        if s is not None:
            for fn in (lambda: s.shutdown(socket.SHUT_RDWR), s.close):
                try:
                    fn()
                except OSError:
                    pass

    def _run(self):
        while not self.stop_flag:
            with self.cond:
                while not self.stop_flag and (self.privacy_mode or (self.clients == 0 and not self._pending_cmds)):
                    self.cond.wait(timeout=1.0)
                if self.stop_flag:
                    break
            s = None
            try:
                s = socket.create_connection((self.ip, self.port), timeout=5.0)
                with self.sock_lock:
                    self.sock = s
                self.error = ""
                self._session(s)
            except Exception as e:
                if not self.privacy_mode and not self.stop_flag and self.clients > 0:
                    self.error = str(e)
            finally:
                self._close_socket()
                with self.cond:
                    self.connected = False
                    self.fps = 0.0
                    self.cond.notify_all()
            with self.cond:
                if not self.stop_flag and not self.privacy_mode and self.clients > 0:
                    self.cond.wait(timeout=2.0)

    def _session(self, s: socket.socket):
        rdr = _FrameReader(s)
        self.seq_num = 1
        auth_pt = pb_field_bytes(2, self.did.encode()) + pb_field_bytes(3, self.secret.encode())
        with self.send_lock:
            s.sendall(build_ctrl(self.seq_num, CMD_LANAUTH, auth_pt))
            self.seq_num += 1

        session_key = None
        deadline = time.time() + 6.0
        while time.time() < deadline and session_key is None and not self.privacy_mode:
            mt, _, body = rdr.next_frame(timeout=2.5)
            if mt == 4:
                cmd, rseq, rpc, ct = parse_ctrl_exhdr(body)
                if cmd == CMD_LANAUTH:
                    pt = ctrl_decrypt(cmd, rseq, rpc, ct)
                    if pt:
                        f = pb_parse(pt)
                        if 1 in f and isinstance(f[1][0], bytes):
                            session_key = f[1][0]
        if not session_key:
            raise RuntimeError("LanAuth rejected")

        last_avseq = 0
        frags = []
        started = False
        last_media = time.time()
        fps_start = time.time()
        fps_count = 0

        def process(mt, body):
            nonlocal frags, started, last_media, last_avseq, fps_start, fps_count
            if mt == 4:
                cmd, rseq, rpc, ct = parse_ctrl_exhdr(body)
                if rpc == 0:
                    if cmd == CMD_PING:
                        pt = ctrl_decrypt(cmd, rseq, rpc, ct)
                        echo = pb_parse(pt).get(1, [0])[0] if pt else 0
                        pong = (
                            pb_field_varint(1, echo)
                            + pb_field_varint(2, HB_CONST)
                            + pb_field_varint(3, int(time.time() * 1000))
                        )
                        with self.send_lock:
                            s.sendall(build_ctrl(rseq, CMD_PING, pong, flag=0x0D))
                    elif cmd == CMD_HELLO:
                        with self.send_lock:
                            s.sendall(build_ctrl(rseq, CMD_HELLO, pb_field_varint(1, 1), flag=0x0D))
                if cmd == CMD_STATUS and ct and len(ct) % 16 == 0:
                    pt = ctrl_decrypt(cmd, rseq, rpc, ct)
                    if pt:
                        st = decode_status_2780(pt)
                        if st and st.get("battery") is not None:
                            self.battery = st["battery"]
            elif mt == 6 and body:
                last_media = time.time()
                subtype = body[0] & 0x7F
                is_start = bool(body[0] & 0x80)
                if subtype != 4:
                    return
                if is_start:
                    try:
                        _, _, last_avseq, _, _, _ = parse_media_exhdr(body)
                    except ValueError:
                        pass
                    if started and frags:
                        try:
                            jpg = decrypt_media_frame(frags, session_key)
                            if jpg and jpg.startswith(b"\xff\xd8") and jpg.endswith(b"\xff\xd9"):
                                fps_count += 1
                                now = time.time()
                                if now - fps_start >= 1.0:
                                    self.fps = fps_count / (now - fps_start)
                                    fps_count = 0
                                    fps_start = now
                                with self.cond:
                                    self.jpeg = jpg
                                    self.frame_seq += 1
                                    self.cond.notify_all()
                        except Exception:
                            pass
                    frags = [body]
                    started = True
                elif started:
                    frags.append(body)

        def pump(dur):
            end = time.time() + dur
            while time.time() < end and not self.privacy_mode and not self.stop_flag:
                try:
                    mt, _, body = rdr.next_frame(timeout=max(0.05, end - time.time()))
                    process(mt, body)
                except TimeoutError:
                    break

        with self.send_lock:
            s.sendall(build_ctrl(self.seq_num, CMD_HELLO, pb_field_varint(1, 1)))
            self.seq_num += 1
        pump(0.2)

        # Flush any pending controls (night mode / flip)
        with self.cond:
            queued = list(self._pending_cmds)
            self._pending_cmds.clear()
        for qcmd, qpt in queued:
            with self.send_lock:
                s.sendall(build_ctrl(self.seq_num, qcmd, qpt))
                self.seq_num += 1
            pump(0.1)

        if self.clients == 0:
            # Connected only to apply a control command; disconnect cleanly
            return

        for cmd in (2653, 2645, CMD_VIDEOPLAY):
            with self.send_lock:
                s.sendall(build_ctrl(self.seq_num, cmd, b""))
                self.seq_num += 1
            pump(0.1)

        self.connected = True
        last_media = time.time()
        last_ping = 0.0

        while not self.stop_flag and not self.privacy_mode and self.clients > 0:
            now = time.time()
            if now - last_ping >= 0.25:
                ping_pt = pb_field_varint(1, int(now * 1000)) + pb_field_varint(4, last_avseq)
                with self.send_lock:
                    s.sendall(build_ctrl(self.seq_num, CMD_PING, ping_pt))
                    self.seq_num += 1
                last_ping = now
            try:
                mt, _, body = rdr.next_frame(timeout=0.3)
                process(mt, body)
            except TimeoutError:
                pass
            if time.time() - last_media > 6.5:
                raise RuntimeError("media stalled")
