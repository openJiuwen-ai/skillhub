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
PROTO = "X-Forwarded-Proto"
pytestmark = pytest.mark.skipif(not NGINX, reason="nginx not installed")


class _Echo(BaseHTTPRequestHandler):
    def log_message(self, *args):
        pass

    def _echo_request(self):
        size = int(self.headers.get("Content-Length", 0))
        data = {"headers": dict(self.headers), "path": self.path, "size": len(self.rfile.read(size))}
        self.send_response(200)
        self.end_headers()
        self.wfile.write(json.dumps(data).encode("utf-8"))

    do_GET = _echo_request
    do_POST = _echo_request


def _render(tmp_path, profile, manager, upstream, port):
    for name in ("logs", "temp", "conf.d"):
        (tmp_path / name).mkdir()
    main = (TEMPLATES / "nginx.conf").read_text(encoding="utf-8")
    main = (main.replace("user  nginx;", "").replace("worker_processes  auto;", "worker_processes 1;")
            .replace("include       /etc/nginx/mime.types;", "").replace("/etc/nginx/conf.d/", "conf.d/")
            .replace("/var/log/nginx/", "logs/"))
    (tmp_path / "nginx.conf").write_text(main, encoding="utf-8")
    template = (TEMPLATES / f"default.{profile}.conf.template").read_text(encoding="utf-8")
    template = (template.replace("listen 9002;", f"listen 127.0.0.1:{port};")
                .replace("${BACKEND_URL}", "127.0.0.1").replace("${BACKEND_PORT}", str(upstream))
                .replace("${MINDAGENT_MANAGER_IP}", manager))
    (tmp_path / "conf.d/default.conf").write_text(template, encoding="utf-8")


@pytest.mark.parametrize("profile,manager", [("root", "127.0.0.1"), ("hub", "127.0.0.1"), ("root", "")])
def test_shared_listener_and_upload(tmp_path, profile, manager):
    with ThreadingHTTPServer(("127.0.0.1", 0), _Echo) as upstream:
        with socket.socket() as a:
            a.bind(("127.0.0.1", 0))
            port = a.getsockname()[1]
        _render(tmp_path, profile, manager, upstream.server_port, port)
        cmd = [NGINX, "-p", tmp_path.as_posix() + "/", "-c", "nginx.conf"]
        opts = dict(cwd=tmp_path, creationflags=getattr(subprocess, "CREATE_NO_WINDOW", 0))
        subprocess.run(cmd + ["-t"], **opts, check=True, timeout=10)
        thread = threading.Thread(target=upstream.serve_forever, kwargs={"poll_interval": 0.05})
        thread.start()
        proc = subprocess.Popen(cmd + ["-g", "daemon off;"], **opts)
        try:
            base = f"http://127.0.0.1:{port}"
            with (
                httpx.Client(base_url=base, trust_env=False, timeout=5) as client,
                httpx.Client(base_url=base, transport=httpx.HTTPTransport(local_address="127.0.0.2")) as direct,
            ):
                for _ in range(40):
                    assert proc.poll() is None
                    try:
                        if client.get("/health", timeout=0.2).status_code == 200:
                            break
                    except (httpx.ConnectError, httpx.TimeoutException):
                        time.sleep(0.05)
                else:
                    pytest.fail((tmp_path / "logs/error.log").read_text(encoding="utf-8"))
                for prefix in (("", "/hub") if profile == "hub" else ("",)):
                    for action in ("start", "callback"):
                        path = f"/api/v1/auth/oauth/agentos/{action}?code=hidden"
                        url = prefix + path
                        headers = {PROTO: "https", "Host": "hub.example:8097"}
                        forwarded = client.get(url, headers=headers).json()
                        assert forwarded["path"] == path
                        assert forwarded["headers"]["Host"] == "hub.example:8097"
                        assert forwarded["headers"].get(PROTO) == ("https" if manager else None)
                        for bad in ({}, {PROTO: "http"}, {PROTO: "unknown"}, [(PROTO, "https")] * 2):
                            assert PROTO not in client.get(url, headers=bad).json()["headers"]
                        # 旧版和 Manager 共用同一监听。外部协议头和转发来源均不可改变直连判定。
                        for old in ({}, {PROTO: "https", "X-Forwarded-For": "127.0.0.1"}):
                            actual = direct.get(url, headers=old).json()["headers"]
                            assert actual.get(PROTO) == ("http" if manager else None)
                    for path in ("/api/v1/auth/oauth/agentos/session", "/api/v1/plugins"):
                        result = client.post(prefix + path, headers={PROTO: "https"}, content=b"x" * 1100000)
                        assert result.status_code == 200
                        data = result.json()
                        assert data["path"] == path
                        assert data["size"] == 1100000
                        assert data["headers"][PROTO] == "http"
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
