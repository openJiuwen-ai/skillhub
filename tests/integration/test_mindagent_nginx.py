# Copyright (c) Huawei Technologies Co., Ltd. 2026. All rights reserved.

"""Run with nginx on PATH. Exercise both shipped templates using only loopback sockets."""

import json
import shutil
import socket
import subprocess
import threading
import time
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
from pathlib import Path

import httpx
import pytest

NGINX = shutil.which("nginx")
TEMPLATES = Path(__file__).resolve().parents[2] / "frontend/nginx"
MARKER = "X-MindAgent-Legacy-Transport"
pytestmark = pytest.mark.skipif(not NGINX, reason="nginx not installed")


class _Echo(BaseHTTPRequestHandler):
    def log_message(self, *args):
        pass

    def do_POST(self):
        size = int(self.headers.get("Content-Length", 0))
        data = {"headers": dict(self.headers), "path": self.path, "size": len(self.rfile.read(size))}
        self.send_response(200)
        self.end_headers()
        self.wfile.write(json.dumps(data).encode("utf-8"))


def _render(tmp_path, profile, manager, upstream, old, new):
    for name in ("logs", "temp", "conf.d"):
        (tmp_path / name).mkdir()
    main = (TEMPLATES / "nginx.conf").read_text(encoding="utf-8")
    main = (main.replace("user  nginx;", "").replace("worker_processes  auto;", "worker_processes 1;")
            .replace("include       /etc/nginx/mime.types;", "").replace("/etc/nginx/conf.d/", "conf.d/")
            .replace("/var/log/nginx/", "logs/").replace("9003", str(new)))
    (tmp_path / "nginx.conf").write_text(main, encoding="utf-8")
    template = (TEMPLATES / f"default.{profile}.conf.template").read_text(encoding="utf-8")
    template = (template.replace("listen ", "listen 127.0.0.1:")
                .replace("9002", str(old)).replace("9003", str(new))
                .replace("${BACKEND_URL}", "127.0.0.1").replace("${BACKEND_PORT}", str(upstream))
                .replace("${MINDAGENT_MANAGER_IP}", manager))
    (tmp_path / "conf.d/default.conf").write_text(template, encoding="utf-8")


@pytest.mark.parametrize("profile,manager", [("root", "127.0.0.1"), ("hub", "127.0.0.1"), ("root", "")])
def test_listeners_and_upload(tmp_path, profile, manager):
    with ThreadingHTTPServer(("127.0.0.1", 0), _Echo) as upstream:
        with socket.socket() as a, socket.socket() as b:
            a.bind(("127.0.0.1", 0))
            b.bind(("127.0.0.1", 0))
            old, new = a.getsockname()[1], b.getsockname()[1]
        _render(tmp_path, profile, manager, upstream.server_port, old, new)
        cmd = [NGINX, "-p", tmp_path.as_posix() + "/", "-c", "nginx.conf"]
        opts = dict(cwd=tmp_path, creationflags=getattr(subprocess, "CREATE_NO_WINDOW", 0))
        subprocess.run(cmd + ["-t"], **opts, check=True, timeout=10)
        thread = threading.Thread(target=upstream.serve_forever, kwargs={"poll_interval": 0.05})
        thread.start()
        proc = subprocess.Popen(cmd + ["-g", "daemon off;"], **opts)
        try:
            with httpx.Client(trust_env=False, timeout=5) as client:
                for _ in range(40):
                    assert proc.poll() is None
                    try:
                        if client.get(f"http://127.0.0.1:{old}/health", timeout=0.2).status_code == 200:
                            break
                    except (httpx.ConnectError, httpx.TimeoutException):
                        time.sleep(0.05)
                else:
                    pytest.fail((tmp_path / "logs/error.log").read_text(encoding="utf-8"))
                for port, scheme, host in ((old, "http", "hub.example:8098"), (new, "https", "hub.example:8097")):
                    for path in ("/api/v1/auth/test?code=hidden", "/api/v1/plugins"):
                        prefix = "/hub" if profile == "hub" else ""
                        forged = "https" if scheme == "http" else "http"
                        result = client.post(
                            f"http://127.0.0.1:{port}{prefix}{path}",
                            headers={MARKER: forged, "X-Forwarded-Proto": forged, "Host": host},
                            content=b"x" * 1100000,
                        )
                        if port == new and not manager:
                            assert result.status_code == 403
                            continue
                        assert result.status_code == 200
                        data = result.json()
                        assert data["path"] == path
                        assert data["size"] == 1100000
                        assert data["headers"][MARKER] == data["headers"]["X-Forwarded-Proto"] == scheme
                        assert data["headers"]["Host"] == data["headers"]["X-Forwarded-Host"] == host
                        assert data["headers"]["X-Forwarded-Port"] == host.split(":")[1]
        finally:
            upstream.shutdown()
            thread.join()
            if proc.poll() is None:
                try:
                    subprocess.run(cmd + ["-s", "quit"], **opts, timeout=10, check=True)
                    proc.wait(timeout=10)
                finally:
                    if proc.poll() is None:
                        proc.kill()
                        proc.wait(timeout=5)
        assert "hidden" not in (tmp_path / "logs/access.log").read_text(encoding="utf-8")
