#!/usr/bin/env python3
"""
fiesta-receiver: a tiny file receiver for Fiesta Toolkit (the head-unit app).
Runs on the home server and saves whatever the head unit sends into ~/fiesta-dump/.

  PUT  /<folder>/<path>   save a file (Content-Length or chunked)
  GET  /ping              "fiesta-receiver ok"
  GET  /<folder>/...      list a folder / download a file (so the files can be checked from the Mac)

Only accepts connections from the home network (192.168.x.x / 10.x / 172.16-31.x). No passwords travel.
"""
import http.server, ipaddress, os, socketserver, sys, urllib.parse, html

BASE = os.path.expanduser(os.environ.get("FIESTA_DUMP", "~/fiesta-dump"))
PORT = int(os.environ.get("FIESTA_PORT", "8765"))


def safe_path(url_path):
    p = urllib.parse.unquote(urllib.parse.urlparse(url_path).path).lstrip("/")
    full = os.path.realpath(os.path.join(BASE, p))
    if not (full == os.path.realpath(BASE) or full.startswith(os.path.realpath(BASE) + os.sep)):
        raise ValueError("outside dump folder")
    return full


class H(http.server.BaseHTTPRequestHandler):
    protocol_version = "HTTP/1.1"

    def _local(self):
        ip = ipaddress.ip_address(self.client_address[0])
        if ip.is_private or ip.is_loopback:
            return True
        self.send_error(403, "home network only")
        return False

    def _reply(self, code, text, ctype="text/plain; charset=utf-8"):
        b = text.encode()
        self.send_response(code)
        self.send_header("Content-Type", ctype)
        self.send_header("Content-Length", str(len(b)))
        self.end_headers()
        self.wfile.write(b)

    def do_PUT(self):
        if not self._local():
            return
        try:
            dest = safe_path(self.path)
        except ValueError as e:
            return self._reply(400, str(e))
        os.makedirs(os.path.dirname(dest), exist_ok=True)
        tmp = dest + ".part"
        total = 0
        with open(tmp, "wb") as f:
            if self.headers.get("Transfer-Encoding", "").lower() == "chunked":
                while True:
                    line = self.rfile.readline().strip()
                    size = int(line.split(b";")[0], 16)
                    if size == 0:
                        self.rfile.readline()
                        break
                    left = size
                    while left:
                        chunk = self.rfile.read(min(left, 1 << 20))
                        if not chunk:
                            raise IOError("connection closed")
                        f.write(chunk)
                        left -= len(chunk)
                        total += len(chunk)
                    self.rfile.readline()
            else:
                left = int(self.headers.get("Content-Length", "0"))
                while left:
                    chunk = self.rfile.read(min(left, 1 << 20))
                    if not chunk:
                        raise IOError("connection closed")
                    f.write(chunk)
                    left -= len(chunk)
                    total += len(chunk)
        os.replace(tmp, dest)
        print(f"saved {os.path.relpath(dest, BASE)} ({total} bytes)", flush=True)
        self._reply(201, "ok")

    do_POST = do_PUT

    def do_GET(self):
        if not self._local():
            return
        if self.path.rstrip("/") == "/ping":
            return self._reply(200, "fiesta-receiver ok")
        try:
            p = safe_path(self.path)
        except ValueError as e:
            return self._reply(400, str(e))
        if os.path.isdir(p):
            rows = []
            for n in sorted(os.listdir(p)):
                fp = os.path.join(p, n)
                rows.append(f"{n}{'/' if os.path.isdir(fp) else ''}\t{os.path.getsize(fp) if os.path.isfile(fp) else ''}")
            return self._reply(200, "\n".join(rows) + "\n")
        if os.path.isfile(p):
            self.send_response(200)
            self.send_header("Content-Type", "application/octet-stream")
            self.send_header("Content-Length", str(os.path.getsize(p)))
            self.end_headers()
            with open(p, "rb") as f:
                while True:
                    b = f.read(1 << 20)
                    if not b:
                        break
                    self.wfile.write(b)
            return
        self._reply(404, "not found")

    def log_message(self, fmt, *args):
        pass


class Server(socketserver.ThreadingMixIn, http.server.HTTPServer):
    daemon_threads = True
    allow_reuse_address = True


if __name__ == "__main__":
    os.makedirs(BASE, exist_ok=True)
    print(f"fiesta-receiver: saving to {BASE} on port {PORT}", flush=True)
    Server(("0.0.0.0", PORT), H).serve_forever()
