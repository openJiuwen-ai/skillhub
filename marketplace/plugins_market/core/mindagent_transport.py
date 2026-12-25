# Copyright (c) Huawei Technologies Co., Ltd. 2026. All rights reserved.

"""MindAgent 的入口识别。只有受信前端的单个 http 标记可选用旧地址。"""

import ssl
from contextvars import ContextVar
from functools import lru_cache
from urllib.parse import urlsplit

import certifi
from starlette.datastructures import Headers
from starlette.responses import JSONResponse
from starlette.types import ASGIApp, Receive, Scope, Send

from plugins_market.core.config import settings

_transport = ContextVar("mindagent_transport", default="https")


def current_transport() -> str | None:
    """独立部署不绑定入口。后台任务和缺少标记的请求使用新版地址。"""
    if settings.mindagent_frontend_ip is None:
        return None
    return _transport.get()


class MindAgentTransportMiddleware:
    def __init__(self, app: ASGIApp):
        self.app = app

    async def __call__(self, scope: Scope, receive: Receive, send: Send) -> None:
        if scope["type"] != "http" or scope["path"] == "/api/health":
            await self.app(scope, receive, send)
            return

        # Uvicorn 重写 X-Forwarded-For 后将 client 端口置 0，不可将其作为 TCP 对端。
        peer = scope.get("client")
        if not peer or not peer[1] or peer[0] != str(settings.mindagent_frontend_ip):
            await JSONResponse({"detail": "Untrusted frontend"}, status_code=403)(scope, receive, send)
            return
        markers = Headers(scope=scope).getlist("x-mindagent-legacy-transport")
        scheme = "http" if markers == ["http"] else "https"
        if scheme == "http" and not settings.legacy_client_http_enabled:
            response = JSONResponse(
                {"detail": "HTTP compatibility disabled. Upgrade the client."}, status_code=403,
            )
            await response(scope, receive, send)
            return

        token = _transport.set(scheme)
        try:
            await self.app({**scope, "scheme": scheme}, receive, send)
        finally:
            _transport.reset(token)


def agentos_redirect_uri() -> str:
    if current_transport() == "http":
        return settings.agentos_oauth_legacy_redirect_uri
    return settings.agentos_oauth_redirect_uri


def frontend_origin(*, agentos: bool) -> str:
    origin = settings.oauth_frontend_origin.rstrip("/")
    if agentos and current_transport() == "http" and settings.agentos_oauth_enabled:
        legacy = urlsplit(settings.agentos_oauth_legacy_redirect_uri)
        return f"http://{legacy.netloc}{urlsplit(origin).path}"
    return origin


@lru_cache(maxsize=2)
def _agentos_context(ca_file: str) -> ssl.SSLContext:
    context = ssl.create_default_context(cafile=certifi.where())
    if ca_file:
        context.load_verify_locations(cafile=ca_file)
    context.minimum_version = ssl.TLSVersion.TLSv1_2
    context.hostname_checks_common_name = False
    return context


def agentos_http_options() -> dict:
    if settings.mindagent_frontend_ip is None:
        return {}
    return {"verify": _agentos_context(settings.ssl_cert_file), "trust_env": False}
