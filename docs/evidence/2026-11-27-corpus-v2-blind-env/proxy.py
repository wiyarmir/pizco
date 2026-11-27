#!/usr/bin/env python3
"""Logging pass-through proxy to api.anthropic.com. Logs every request body (never headers) to <logdir>/<n>.json."""
import http.client, http.server, json, os, ssl, sys, threading, itertools
LOGDIR = sys.argv[2]; PORT = int(sys.argv[1]); READY = sys.argv[3]; counter = itertools.count(1); lock = threading.Lock()
class H(http.server.BaseHTTPRequestHandler):
    protocol_version = "HTTP/1.1"
    def log_message(self, *a): pass
    def _go(self):
        n = next(counter)
        body = self.rfile.read(int(self.headers.get("Content-Length") or 0))
        with open(os.path.join(LOGDIR, f"{n:04d}.json"), "wb") as f:
            f.write(json.dumps({"method": self.command, "path": self.path}).encode() + b"\n" + body)
        hdrs = {k: v for k, v in self.headers.items() if k.lower() not in ("host", "connection", "accept-encoding", "content-length")}
        hdrs["Host"] = "api.anthropic.com"; hdrs["Accept-Encoding"] = "identity"
        c = http.client.HTTPSConnection("api.anthropic.com", context=ssl.create_default_context(), timeout=600)
        c.request(self.command, self.path, body=body if body else None, headers=hdrs)
        r = c.getresponse()
        self.send_response(r.status)
        for k, v in r.getheaders():
            if k.lower() not in ("transfer-encoding", "content-length", "connection", "content-encoding"):
                self.send_header(k, v)
        self.send_header("Transfer-Encoding", "chunked"); self.send_header("Connection", "close"); self.end_headers()
        while True:
            chunk = r.read1(65536)
            if not chunk: break
            self.wfile.write(b"%x\r\n" % len(chunk) + chunk + b"\r\n"); self.wfile.flush()
        self.wfile.write(b"0\r\n\r\n"); self.wfile.flush(); c.close()
    do_GET = do_POST = do_PUT = do_DELETE = do_PATCH = _go
    def do_HEAD(self): self._go()
srv = http.server.ThreadingHTTPServer(("127.0.0.1", PORT), H)
open(READY, "w").write(f"{os.getpid()} {PORT}")
srv.serve_forever()
