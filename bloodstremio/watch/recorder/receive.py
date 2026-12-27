#!/usr/bin/env python3
"""Collects what the watch's motion recorder sends, one file per recording, outside the repository.

The watch reaches this computer through its phone: with the phone on adb (cable or wireless),
    adb -s PHONE reverse tcp:47402 tcp:47402
then ./receive.py, and open the recorder on the watch. Afterwards: adb -s PHONE reverse --remove tcp:47402
"""
import base64
import json
import os
import sys
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer

PORT = 47402  # `URL` in source/Outbox.mc
KINDS = ("hello", "movement", "ordinary", "speed")
folder = os.path.expanduser(sys.argv[1] if len(sys.argv) > 1 else "~/.cache/bloodstremio-watch-recordings")


def samples(part, key):
    return len(base64.b64decode(part.get(key, ""))) // 6


class Receiver(BaseHTTPRequestHandler):
    timeout = 10

    def do_POST(self):
        body = self.rfile.read(min(int(self.headers["Content-Length"]), 100_000))
        try:
            part = json.loads(body)
            kind, take = part["kind"], int(part["take"])
            if kind not in KINDS:
                raise ValueError(kind)
            name, line = f"{take}-{kind}.jsonl", json.dumps(part).encode()
            if "accel" in part:
                print(kind, take, part["part"], f"{len(part['batches'].split())} batches, {samples(part, 'accel')} accelerometer,"
                      f" {samples(part, 'turn')} gyroscope, {len(part['cues'].split())} buzzes", flush=True)
            else:
                print(kind, take, part.get("results", ""), flush=True)
        except (KeyError, TypeError, ValueError):
            # Kept as it came: refusing it would hold up all that waits behind it on the watch.
            name, line = "unreadable", body
            print("not understood, kept in 'unreadable'", flush=True)
        # The watch lets go of a part once it has the answer: on the disk first.
        with open(os.path.join(folder, name), "ab") as out:
            out.write(line + b"\n")
            out.flush()
            os.fsync(out.fileno())
        body = b'{"ok":true}'
        self.send_response(200)
        self.send_header("Content-Type", "application/json")
        self.send_header("Content-Length", str(len(body)))
        self.end_headers()
        self.wfile.write(body)

    def log_message(self, *_):
        pass


os.makedirs(folder, mode=0o700, exist_ok=True)
print("into", folder, flush=True)
ThreadingHTTPServer(("127.0.0.1", PORT), Receiver).serve_forever()
