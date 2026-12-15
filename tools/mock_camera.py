#!/usr/bin/env python3
"""
Câmera PTZ de mentira, para testar o app sem câmera de verdade.

Fala VISCA por TCP (puro), UDP (puro) e UDP "estilo Sony" (com cabeçalho de 8 bytes), e responde DESCRIBE de RTSP.
Cada comando VISCA recebido vai para o arquivo de registro (--log), uma linha por comando: "TRANSPORTE bytes em hexa".

Uso:  mock_camera.py --tcp 25678 --udp 21259 --sony 25238 --rtsp 25554 --rtsp-paths /live/av1,/live/av0 --log /tmp/cam.log
      (porta 0 = esse jeito fica desligado)
"""
import argparse
import base64
import hashlib
import re
import socket
import socketserver
import struct
import sys
import threading


class Cam:
    def __init__(self, logpath):
        self.lock = threading.Lock()
        self.logpath = logpath
        self.pan = 0x0100
        self.tilt = -0x0100
        self.zoom = 0x0000
        # tracking (IA): none = não tem; A / B = tipos de comando; A-nostate = tipo A mas não informa o estado;
        # A-ackonly = tipo A que só responde "aceitei" (sem "terminei"); C = família "Real-time Tracking"; silent = nunca responde
        self.track_family = "none"
        self.track_on = False
        self.track_mode = 0  # tipo C: 0 = desligado, 1 a 4 = modos de tracking

    def log(self, transport, data, extra=""):
        line = "%s%s %s\n" % (transport, (" " + extra) if extra else "", " ".join("%02X" % b for b in data))
        with self.lock:
            with open(self.logpath, "a") as f:
                f.write(line)

    def log_text(self, transport, text):
        with self.lock:
            with open(self.logpath, "a") as f:
                f.write("%s %s\n" % (transport, text))

    @staticmethod
    def join(b):
        return ((b[0] & 15) << 12) | ((b[1] & 15) << 8) | ((b[2] & 15) << 4) | (b[3] & 15)

    @staticmethod
    def nib(v):
        v &= 0xFFFF
        return bytes([(v >> 12) & 15, (v >> 8) & 15, (v >> 4) & 15, v & 15])

    def handle(self, p):
        """p = um pacote VISCA inteiro (81 ... FF). Devolve a lista de respostas."""
        if len(p) < 3 or p[0] != 0x81 or p[-1] != 0xFF:
            return [bytes([0x90, 0x60, 0x02, 0xFF])]
        kind = p[1]
        with self.lock:
            if kind == 0x0A and self.track_family != "none":
                return self.handle_track(p)
            if kind == 0x01:  # comando
                if p[2:4] == bytes([0x06, 0x02]) and len(p) == 15:
                    pan = self.join(p[6:10])
                    tilt = self.join(p[10:14])
                    self.pan = pan - 0x10000 if pan >= 0x8000 else pan
                    self.tilt = tilt - 0x10000 if tilt >= 0x8000 else tilt
                elif p[2:4] == bytes([0x04, 0x47]) and len(p) == 9:
                    self.zoom = self.join(p[4:8])
                return [bytes([0x90, 0x41, 0xFF]), bytes([0x90, 0x51, 0xFF])]
            if kind == 0x09:  # pergunta
                if p[2:5] == bytes([0x7E, 0x11, 0x54]) and len(p) == 6 and self.track_family in ("A", "B"):
                    return [bytes([0x90, 0x50, 0x02 if self.track_on else 0x03, 0xFF])]
                if p[2:4] == bytes([0x01, 0x32]) and len(p) == 5 and self.track_family == "C":
                    return [bytes([0x90, 0x50, self.track_mode if self.track_on else 0x00, 0xFF])]
                if p[2:4] == bytes([0x04, 0x00]):
                    return [bytes([0x90, 0x50, 0x02, 0xFF])]
                if p[2:4] == bytes([0x06, 0x12]):
                    return [bytes([0x90, 0x50]) + self.nib(self.pan) + self.nib(self.tilt) + bytes([0xFF])]
                if p[2:4] == bytes([0x04, 0x47]):
                    return [bytes([0x90, 0x50]) + self.nib(self.zoom) + bytes([0xFF])]
        return [bytes([0x90, 0x60, 0x02, 0xFF])]


def _track_cmd(self, p):
    fam = self.track_family
    if fam == "silent":
        return []  # aceita e nunca responde
    if len(p) == 6 and p[2] == 0x11:
        if fam in ("A", "A-nostate", "A-ackonly") and p[3] == 0x54 and p[4] in (2, 3):
            self.track_on = p[4] == 2
            ack = 0x42 if self.track_on else 0x41
            if fam == "A-ackonly":
                return [bytes([0x90, ack, 0xFF])]  # só "aceitei"; o "terminei" nunca vem
            return [bytes([0x90, ack, 0xFF]), bytes([0x90, ack + 0x10, 0xFF])]
        if fam == "B" and p[3] == 0xA3 and p[4] in (0, 1):
            self.track_on = p[4] == 1
            return [bytes([0x90, 0x41, 0xFF]), bytes([0x90, 0x51, 0xFF])]
    if fam == "C" and len(p) == 9 and p[2:7] == bytes([0x01, 0x32, 0x00, 0x00, 0x02]) and p[7] <= 4:
        self.track_mode = p[7]
        self.track_on = p[7] != 0
        return [bytes([0x90, 0x41, 0xFF]), bytes([0x90, 0x51, 0xFF])]
    return [bytes([0x90, 0x60, 0x02, 0xFF])]


Cam.handle_track = _track_cmd


def split_visca(buf):
    out = []
    start = 0
    for i, b in enumerate(buf):
        if b == 0xFF:
            out.append(bytes(buf[start:i + 1]))
            start = i + 1
    return out, bytes(buf[start:])


def serve_tcp(cam, port):
    class H(socketserver.BaseRequestHandler):
        def handle(self):
            acc = b""
            while True:
                try:
                    d = self.request.recv(1024)
                except OSError:
                    return
                if not d:
                    return
                pkts, acc = split_visca(acc + d)
                for p in pkts:
                    cam.log("TCP", p)
                    for r in cam.handle(p):
                        try:
                            self.request.sendall(r)
                        except OSError:
                            return

    class S(socketserver.ThreadingTCPServer):
        allow_reuse_address = True
        daemon_threads = True

    srv = S(("127.0.0.1", port), H)
    threading.Thread(target=srv.serve_forever, daemon=True).start()


def serve_udp(cam, port):
    s = socket.socket(socket.AF_INET, socket.SOCK_DGRAM)
    s.setsockopt(socket.SOL_SOCKET, socket.SO_REUSEADDR, 1)
    s.bind(("127.0.0.1", port))

    def loop():
        while True:
            d, addr = s.recvfrom(2048)
            pkts, _ = split_visca(d)
            for p in pkts:
                cam.log("UDP", p)
                for r in cam.handle(p):
                    s.sendto(r, addr)

    threading.Thread(target=loop, daemon=True).start()


def serve_sony(cam, port):
    s = socket.socket(socket.AF_INET, socket.SOCK_DGRAM)
    s.setsockopt(socket.SOL_SOCKET, socket.SO_REUSEADDR, 1)
    s.bind(("127.0.0.1", port))

    def loop():
        while True:
            d, addr = s.recvfrom(2048)
            if len(d) < 8:
                continue
            ptype, plen, seq = struct.unpack(">HHI", d[:8])
            payload = d[8:8 + plen]
            if ptype == 0x0200:  # zerar contagem
                cam.log_text("SONY", "RESET seq=%d" % seq)
                s.sendto(struct.pack(">HHI", 0x0201, 1, seq) + b"\x01", addr)
                continue
            if ptype in (0x0100, 0x0110):
                cam.log("SONY", payload, "seq=%d" % seq)
                for r in cam.handle(payload):
                    s.sendto(struct.pack(">HHI", 0x0111, len(r), seq) + r, addr)

    threading.Thread(target=loop, daemon=True).start()


RTSP_USER = "admin"
RTSP_PASS = "1234"
RTSP_REALM = "cam"
RTSP_NONCE = "abc123def456"


def _md5(t):
    return hashlib.md5(t.encode("latin1")).hexdigest()


def _auth_ok(mode, header_lines, method, uri):
    """Confere o cabeçalho Authorization (Basic ou Digest) contra usuário/senha fixos do teste."""
    value = None
    for line in header_lines:
        if line.lower().startswith("authorization:"):
            value = line.split(":", 1)[1].strip()
    if value is None:
        return False
    if mode == "basic":
        if not value.lower().startswith("basic "):
            return False
        return base64.b64decode(value[6:].strip()).decode("latin1") == "%s:%s" % (RTSP_USER, RTSP_PASS)
    if not value.lower().startswith("digest "):
        return False
    kv = dict((m.group(1).lower(), m.group(3) if m.group(3) is not None else m.group(2))
              for m in re.finditer(r'(\w+)=("([^"]*)"|[^,\s]*)', value[7:]))
    if kv.get("username") != RTSP_USER or kv.get("nonce") != RTSP_NONCE or kv.get("uri") != uri:
        return False
    ha1 = _md5("%s:%s:%s" % (RTSP_USER, RTSP_REALM, RTSP_PASS))
    ha2 = _md5("%s:%s" % (method, uri))
    if mode == "digestqop":
        expect = _md5("%s:%s:%s:%s:%s:%s" % (ha1, RTSP_NONCE, kv.get("nc"), kv.get("cnonce"), kv.get("qop"), ha2))
    else:
        expect = _md5("%s:%s:%s" % (ha1, RTSP_NONCE, ha2))
    return kv.get("response") == expect


def serve_rtsp(cam, port, paths):
    sdp = ("v=0\r\no=- 0 0 IN IP4 127.0.0.1\r\ns=cam\r\nt=0 0\r\n"
           "m=video 0 RTP/AVP 96\r\na=rtpmap:96 H264/90000\r\n")
    ok = "RTSP/1.0 200 OK\r\nCSeq: 1\r\nContent-Type: application/sdp\r\nContent-Length: %d\r\n\r\n%s" % (len(sdp), sdp)
    protected = {"/basic": "basic", "/digest": "digest", "/digestqop": "digestqop"}

    class H(socketserver.BaseRequestHandler):
        def handle(self):
            try:
                data = b""
                while b"\r\n\r\n" not in data:
                    d = self.request.recv(2048)
                    if not d:
                        return
                    data += d
                lines = data.decode("latin1").split("\r\n")
                first = lines[0]
                parts = first.split(" ")
                method = parts[0]
                url = parts[1] if len(parts) > 1 else ""
                path = "/" + url.split("//", 1)[-1].split("/", 1)[-1] if "//" in url else url
                cam.log_text("RTSP", first)
                if path == "/auth":
                    resp = "RTSP/1.0 401 Unauthorized\r\nCSeq: 1\r\nWWW-Authenticate: Basic realm=\"cam\"\r\n\r\n"
                elif path in protected:
                    mode = protected[path]
                    if _auth_ok(mode, lines[1:], method, url):
                        cam.log_text("RTSP", "auth ok %s" % mode)
                        resp = ok
                    else:
                        if mode == "basic":
                            ch = 'Basic realm="%s"' % RTSP_REALM
                        elif mode == "digest":
                            ch = 'Digest realm="%s", nonce="%s"' % (RTSP_REALM, RTSP_NONCE)
                        else:
                            ch = 'Digest realm="%s", nonce="%s", qop="auth"' % (RTSP_REALM, RTSP_NONCE)
                        resp = "RTSP/1.0 401 Unauthorized\r\nCSeq: 1\r\nWWW-Authenticate: %s\r\n\r\n" % ch
                elif path in paths:
                    resp = ok
                else:
                    resp = "RTSP/1.0 404 Not Found\r\nCSeq: 1\r\n\r\n"
                self.request.sendall(resp.encode("latin1"))
            except OSError:
                return

    class S(socketserver.ThreadingTCPServer):
        allow_reuse_address = True
        daemon_threads = True

    srv = S(("127.0.0.1", port), H)
    threading.Thread(target=srv.serve_forever, daemon=True).start()


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("--tcp", type=int, default=0)
    ap.add_argument("--udp", type=int, default=0)
    ap.add_argument("--sony", type=int, default=0)
    ap.add_argument("--rtsp", type=int, default=0)
    ap.add_argument("--rtsp-paths", default="/live/av1,/live/av0")
    ap.add_argument("--log", default="/tmp/mockcam.log")
    ap.add_argument("--track", default="none", choices=["none", "A", "B", "C", "A-nostate", "A-ackonly", "silent"])
    ap.add_argument("--track-start", default="off", choices=["on", "off"])
    a = ap.parse_args()
    open(a.log, "w").close()
    cam = Cam(a.log)
    cam.track_family = a.track
    cam.track_on = a.track_start == "on"
    cam.track_mode = 1 if cam.track_on else 0
    if a.tcp:
        serve_tcp(cam, a.tcp)
    if a.udp:
        serve_udp(cam, a.udp)
    if a.sony:
        serve_sony(cam, a.sony)
    if a.rtsp:
        serve_rtsp(cam, a.rtsp, set(a.rtsp_paths.split(",")))
    print("pronto", flush=True)
    threading.Event().wait()


if __name__ == "__main__":
    main()
