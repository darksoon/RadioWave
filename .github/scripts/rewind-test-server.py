#!/usr/bin/env python3
"""Live MP3 station for rewind-test.sh: real time, burst at the start, a new title every 20 s.

Usage: rewind-test-server.py <recording.mp3> <port>
/live, /other   the station (the recording in a loop, ICY titles)
/ogg            something that is no MP3
/ctl/down|up    network loss: ends every connection and refuses new ones
/ctl/stats      total=<connections so far> open=<now> max=<at the same time>
/ctl/reset      starts counting afresh
"""
import sys
import threading
import time
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer

INTERVAL = 16000
BURST_S = 6
TITLE_S = 20
BITRATES = [0, 32, 40, 48, 56, 64, 80, 96, 112, 128, 160, 192, 224, 256, 320, 0]
RATES = [44100, 48000, 32000, 0]


def frames(data):
    """Whole MPEG-1 Layer III frames, so the loop has no broken one."""
    found, at = [], 0
    while at + 4 <= len(data):
        size = 0
        if data[at] == 0xFF and data[at + 1] & 0xFE == 0xFA:
            bitrate, rate = BITRATES[data[at + 2] >> 4], RATES[data[at + 2] >> 2 & 3]
            if bitrate and rate:
                size = 144000 * bitrate // rate + (data[at + 2] >> 1 & 1)
        if size and at + size <= len(data):
            found.append((data[at:at + size], 1152 / rate))
            at += size
        else:
            at += 1
    return found


FRAMES = frames(open(sys.argv[1], "rb").read())
assert len(FRAMES) > 500, "recording has only %d frames" % len(FRAMES)
START = time.time()
lock = threading.Lock()
state = {"down": False, "total": 0, "open": 0, "max": 0}


class Handler(BaseHTTPRequestHandler):
    def log_message(self, *args):
        pass

    def text(self, body, code=200):
        self.send_response(code)
        self.end_headers()
        self.wfile.write(body.encode())

    def do_GET(self):
        path = self.path
        if path.startswith("/ctl/"):
            with lock:
                if path == "/ctl/down":
                    state["down"] = True
                elif path == "/ctl/up":
                    state["down"] = False
                elif path == "/ctl/reset":
                    state.update(total=0, max=state["open"])
                body = "total=%(total)d open=%(open)d max=%(max)d" % state
            return self.text(body)
        if state["down"]:
            return self.text("down", 503)
        with lock:
            state["total"] += 1
            state["open"] += 1
            state["max"] = max(state["max"], state["open"])
        try:
            self.send_response(200)
            if path == "/ogg":
                self.send_header("Content-Type", "application/ogg")
                self.end_headers()
                self.wfile.write(b"OggS" + bytes(8000))
                time.sleep(5)
            else:
                self.stream(path.strip("/"))
        except OSError:
            pass
        finally:
            with lock:
                state["open"] -= 1

    def stream(self, name):
        icy = self.headers.get("Icy-MetaData") == "1"
        self.send_header("Content-Type", "audio/mpeg")
        if icy:
            self.send_header("icy-metaint", str(INTERVAL))
        self.end_headers()
        begin, sent, index, pending, shown = time.time(), 0.0, 0, b"", None
        while not state["down"]:
            while sent < time.time() - begin + BURST_S:
                data, seconds = FRAMES[index % len(FRAMES)]
                pending += data
                sent += seconds
                index += 1
            while len(pending) >= INTERVAL:
                self.wfile.write(pending[:INTERVAL])
                pending = pending[INTERVAL:]
                if icy:
                    number = int((time.time() - START) / TITLE_S)
                    title = "Artist %d - Song %s %d" % (number, name, number)
                    meta = b"" if title == shown else ("StreamTitle='%s';" % title).encode()
                    shown = title
                    units = (len(meta) + 15) // 16
                    self.wfile.write(bytes([units]) + meta.ljust(units * 16, b"\0"))
            self.wfile.flush()
            time.sleep(0.1)


ThreadingHTTPServer(("0.0.0.0", int(sys.argv[2])), Handler).serve_forever()
