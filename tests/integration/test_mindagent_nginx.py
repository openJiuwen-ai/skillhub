# Copyright (c) Huawei Technologies Co., Ltd. 2026. All rights reserved.

"""Run with nginx on PATH. Exercise both shipped templates using only loopback sockets."""

import json
import shutil
import socket
import subprocess
import threading
import time
from http.client import HTTPResponse
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
from pathlib import Path

import httpx
import pytest

NGINX = shutil.which("nginx")
TEMPLATES = Path(__file__).resolve().parents[2] / "frontend/nginx"
PROTO = "X-Forwarded-Proto"
REDIRECTS = {
    "/api/v1/auth/oauth/agentos/start": "https://manager.example:9091/api/v1/oauth2/authorize",
    "/api/v1/auth/oauth/agentos/callback": "http://127.0.0.1:12345/publish/oauth/callback",
}
pytestmark = pytest.mark.skipif(not NGINX, reason="nginx not installed")


class _Echo(BaseHTTPRequestHandler):
    def log_message(self, *args):
        pass

    def _echo_request(self):
        if self.path in REDIRECTS:
            self.send_response(302)
            self.send_header("Location", REDIRECTS[self.path])
            self.end_headers()
            return
        if self.path.startswith("/api/v1/auth/oauth/agentos/start/"):
            # FastAPI 规范化尾斜杠时会按内部请求生成绝对地址。
            target = self.path.replace("/start/", "/start", 1)
            self.send_response(307)
            self.send_header("X-Upstream-Host", self.headers["Host"])
            self.send_header("Location", f"http://{self.headers['Host']}{target}")
            self.end_headers()
            return
        size = int(self.headers.get("Content-Length", 0))
        data = {"headers": dict(self.headers), "path": self.path, "size": len(self.rfile.read(size))}
        self.send_response(200)
        self.end_headers()
        self.wfile.write(json.dumps(data).encode("utf-8"))

    do_GET = _echo_request
    do_POST = _echo_request


def _render(tmp_path, profile, upstream, port):
    for name in ("logs", "temp", "conf.d"):
        (tmp_path / name).mkdir()
    main = (TEMPLATES / "nginx.conf").read_text(encoding="utf-8")
    main = (main.replace("user  nginx;", "").replace("worker_processes  auto;", "worker_processes 1;")
            .replace("include       /etc/nginx/mime.types;", "").replace("/etc/nginx/conf.d/", "conf.d/")
            .replace("/var/log/nginx/", "logs/"))
    (tmp_path / "nginx.conf").write_text(main, encoding="utf-8")
    template = (TEMPLATES / f"default.{profile}.conf.template").read_text(encoding="utf-8")
    template = (template.replace("listen 9002;", f"listen 127.0.0.1:{port};")
                .replace("${BACKEND_URL}", "127.0.0.1").replace("${BACKEND_PORT}", str(upstream)))
    (tmp_path / "conf.d/default.conf").write_text(template, encoding="utf-8")


def _assert_api_redirects(client, port, prefix):
    start = f"{prefix}/api/v1/auth/oauth/agentos/start"
    for host in ("hub.example", "Hub.Example:8097"):
        redirect = client.get(start + "/?state=hidden", headers={"Host": host})
        assert redirect.status_code == 307
        assert redirect.headers["X-Upstream-Host"] == "hub.example"
        assert redirect.headers["location"] == start + "?state=hidden"

    # HTTP/1.0 允许省略 Host。不能用会自动补上该头的 HTTPX 客户端。
    with socket.create_connection(("127.0.0.1", port), timeout=5) as conn:
        conn.sendall(f"GET {start}/ HTTP/1.0\r\n\r\n".encode("ascii"))
        with HTTPResponse(conn) as response:
            response.begin()
            assert response.status == 307
            assert response.headers["X-Upstream-Host"] == "_"  # server_name
            assert response.headers["Location"] == start

    for path, target in REDIRECTS.items():
        assert client.get(prefix + path).headers["location"] == target


@pytest.mark.parametrize("profile", ["root", "hub"])
def test_manager_upstream_and_upload(tmp_path, profile):
    with ThreadingHTTPServer(("127.0.0.1", 0), _Echo) as upstream:
        with socket.socket() as a:
            a.bind(("127.0.0.1", 0))
            port = a.getsockname()[1]
        _render(tmp_path, profile, upstream.server_port, port)
        cmd = [NGINX, "-p", tmp_path.as_posix() + "/", "-c", "nginx.conf"]
        opts = dict(cwd=tmp_path, creationflags=getattr(subprocess, "CREATE_NO_WINDOW", 0))
        subprocess.run(cmd + ["-t"], **opts, check=True, timeout=10)
        thread = threading.Thread(target=upstream.serve_forever, kwargs={"poll_interval": 0.05})
        thread.start()
        proc = subprocess.Popen(cmd + ["-g", "daemon off;"], **opts)
        try:
            base = f"http://127.0.0.1:{port}"
            headers = {PROTO: "https", "Host": "hub.example:8097"}
            with httpx.Client(base_url=base, headers=headers, trust_env=False, timeout=5) as client:
                for _ in range(40):
                    assert proc.poll() is None
                    try:
                        if client.get("/health", timeout=0.2).status_code == 200:
                            break
                    except (httpx.ConnectError, httpx.TimeoutException):
                        time.sleep(0.05)
                else:
                    pytest.fail((tmp_path / "logs/error.log").read_text(encoding="utf-8"))
                if profile == "hub":
                    redirect = client.get("/")
                    assert redirect.status_code == 302
                    assert redirect.headers["location"] == "/hub"
                for prefix in (("", "/hub") if profile == "hub" else ("",)):
                    _assert_api_redirects(client, port, prefix)
                    for action in ("start", "callback"):
                        path = f"/api/v1/auth/oauth/agentos/{action}?code=hidden"
                        forwarded = client.get(prefix + path).json()
                        assert forwarded["path"] == path
                        assert forwarded["headers"]["Host"] == "hub.example"
                        # 内部跳使用自身协议，后端根据配置生成 HTTPS 回调。
                        assert forwarded["headers"][PROTO] == "http"
                    for path in ("/api/v1/auth/oauth/agentos/session", "/api/v1/plugins"):
                        result = client.post(prefix + path, content=b"x" * 1100000)
                        assert result.status_code == 200
                        data = result.json()
                        assert data["path"] == path
                        assert data["size"] == 1100000
                        assert data["headers"]["Host"] == "hub.example"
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
