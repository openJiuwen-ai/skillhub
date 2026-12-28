# Copyright (c) Huawei Technologies Co., Ltd. 2026. All rights reserved.

"""一体机只登记一个 HTTPS 回调，TLS 在 Manager 终止。"""

from unittest.mock import Mock
from urllib.parse import parse_qs, urlsplit

import httpx
import pytest
from fastapi import FastAPI
from fastapi.testclient import TestClient
from pydantic import ValidationError

from plugins_market.core import session_store
from plugins_market.core.config import Settings, settings
from plugins_market.core.http_error_logging import register_exception_handlers
from plugins_market.core.log_redaction import redact_sensitive_text
from plugins_market.core.oauth_session_store import _MemoryOAuthStore
from plugins_market.routers import oauth_provider as oauth

PREFIX = "/api/v1/auth/oauth/agentos"
ORIGIN = "https://hub.example:8097"
CALLBACK = f"{PREFIX}/callback"
REDIRECT_URI = ORIGIN + CALLBACK
LOOPBACK = "http://127.0.0.1:12345/publish/oauth/callback"
AGENTOS_URLS = {
    "MARKET_AGENTOS_OAUTH_REDIRECT_URI": REDIRECT_URI,
    "MARKET_AGENTOS_OAUTH_AUTHORIZE_URL": "https://manager.example/authorize",
    "MARKET_AGENTOS_OAUTH_TOKEN_URL": "https://manager.example/token",
    "MARKET_AGENTOS_AUTH_USER_API_URL": "https://manager.example/userinfo",
}


@pytest.fixture
def client(monkeypatch):
    store = _MemoryOAuthStore()
    monkeypatch.setattr("plugins_market.core.http_error_logging.audit_failed_mutation", lambda *a, **kw: None)
    monkeypatch.setattr(session_store, "get_oauth_str_store", lambda: store)
    monkeypatch.setattr(oauth, "get_oauth_str_store", lambda: store)
    monkeypatch.setattr(settings, "agentos_oauth_enabled", True)
    monkeypatch.setattr(settings, "agentos_oauth_client_id", "skillhub")
    monkeypatch.setattr(settings, "agentos_oauth_redirect_uri", REDIRECT_URI)
    monkeypatch.setattr(settings, "oauth_frontend_origin", f"{ORIGIN}/hub")
    monkeypatch.setattr(settings, "session_cookie_secure", "auto")
    monkeypatch.setattr(settings, "agentos_oauth_authorize_url", "https://manager.example/authorize")
    monkeypatch.setattr(settings, "agentos_oauth_token_url", "https://manager.example/token")
    monkeypatch.setattr(settings, "agentos_auth_user_api_url", "https://manager.example/userinfo")
    app = FastAPI()
    app.include_router(oauth.router, prefix="/api/v1/auth")
    register_exception_handlers(app)
    # 模拟 SkillHub 前端到后端的容器内 HTTP 请求。
    with TestClient(app, base_url="http://backend:8100", follow_redirects=False) as test_client:
        yield test_client


@pytest.fixture
def exchanges(monkeypatch):
    calls = []

    async def exchange(self, url, *, data):
        assert url == settings.agentos_oauth_token_url
        calls.append(data["redirect_uri"])
        return httpx.Response(200, json={"access_token": "from-idp"})

    async def profile(provider, token):
        return {"id": "123", "login": "tester"}

    monkeypatch.setattr(httpx.AsyncClient, "post", exchange)
    monkeypatch.setattr(oauth, "fetch_oauth_user_profile", profile)
    return calls


@pytest.mark.parametrize("target", [LOOPBACK, f"{ORIGIN}/hub/login"])
def test_fixed_https_callback_and_one_time_session(client, exchanges, target):
    params = {"redirect_uri": "http://ignored.example/callback"}
    if target == LOOPBACK:
        params["redirect_to"] = target
    start = client.get(
        f"{PREFIX}/start", params=params,
        headers={"Host": "ignored.example", "X-Forwarded-Proto": "http"},
    )
    assert start.status_code == 302
    location = urlsplit(start.headers["location"])
    assert location._replace(query="").geturl() == settings.agentos_oauth_authorize_url
    query = parse_qs(location.query)
    assert query["redirect_uri"] == [REDIRECT_URI]

    # 回调无需识别代理 IP 或协议头，换令牌仍使用已登记的 HTTPS URI。
    callback = {"state": query["state"][0], "code": "one-use"}
    result = client.get(CALLBACK, params=callback)
    assert result.status_code == 302
    url = urlsplit(result.headers["location"])
    assert url._replace(query="").geturl() == target
    replay = client.get(CALLBACK, params=callback)
    assert "SKILLHUB_OAUTH_STATE_INVALID" in replay.headers["location"]
    assert exchanges == [REDIRECT_URI]

    body = {"session": parse_qs(url.query)["oauth_session"][0]}
    session = client.post(f"{PREFIX}/session", json=body)
    assert session.status_code == 200
    assert "from-idp" not in session.text
    cookies = session.headers.get_list("set-cookie")
    assert len(cookies) == 2
    assert all("; Secure" in cookie for cookie in cookies)
    assert client.post(f"{PREFIX}/session", json=body).status_code == 400


@pytest.mark.parametrize("failure", [httpx.ConnectError, httpx.ReadTimeout])
def test_token_failure_logs_type_without_exception_text(client, monkeypatch, failure):
    async def fail_exchange(self, url, *, data):
        raise failure(f"{url}?code=private-code&client_secret=private-secret")

    log = Mock()
    monkeypatch.setattr(oauth, "logger", log)
    monkeypatch.setattr(httpx.AsyncClient, "post", fail_exchange)
    start = client.get(f"{PREFIX}/start")
    state = parse_qs(urlsplit(start.headers["location"]).query)["state"][0]
    result = client.get(CALLBACK, params={"state": state, "code": "one-use"})
    assert "SKILLHUB_OAUTH_REQUEST_FAILED" in result.headers["location"]
    warning = next(call for call in log.warning.call_args_list if call.args[0] == "oauth request failed")
    assert warning.kwargs["exception_type"] == failure.__name__
    assert warning.kwargs["error_code"] == "SKILLHUB_OAUTH_REQUEST_FAILED"
    assert not warning.kwargs.get("exc_info")
    log.exception.assert_not_called()
    assert "private-" not in str(log.method_calls)
    assert "private-" not in result.headers["location"]


@pytest.fixture
def https_agentos(monkeypatch):
    monkeypatch.setenv("MARKET_AGENTOS_OAUTH_ENABLED", "true")
    monkeypatch.setenv("MARKET_OAUTH_FRONTEND_ORIGIN", ORIGIN)
    for key, url in AGENTOS_URLS.items():
        monkeypatch.setenv(key, url)


@pytest.mark.parametrize("key", AGENTOS_URLS)
@pytest.mark.parametrize("bad_url", ["", "http://manager.example/api", "https:///api"])
def test_https_frontend_requires_all_agentos_urls(monkeypatch, https_agentos, key, bad_url):
    monkeypatch.setenv(key, bad_url)
    with pytest.raises(ValidationError, match=key):
        Settings(_env_file=None)


def test_https_frontend_requires_https_callback(monkeypatch, https_agentos):
    key = "MARKET_AGENTOS_OAUTH_REDIRECT_URI"
    for configured in (REDIRECT_URI, f"https://hub.example:9443/hub{CALLBACK}?tenant=demo"):
        monkeypatch.setenv(key, configured)
        assert Settings(_env_file=None).agentos_oauth_redirect_uri == configured
    for invalid in (
        ORIGIN, f"http://hub.example:8098{CALLBACK}", f"https://*.example{CALLBACK}",
        f"https://user@hub.example{CALLBACK}", f"https://hub.example:0{CALLBACK}",
        f"https://hub.example:65536{CALLBACK}", f"{REDIRECT_URI}#fragment",
    ):
        monkeypatch.setenv(key, invalid)
        with pytest.raises(ValidationError):
            Settings(_env_file=None)


def test_disabled_agentos_and_local_development(monkeypatch):
    monkeypatch.setenv("MARKET_OAUTH_FRONTEND_ORIGIN", ORIGIN)
    monkeypatch.setenv("MARKET_AGENTOS_OAUTH_ENABLED", "false")
    monkeypatch.setenv("MARKET_AGENTOS_OAUTH_TOKEN_URL", "http://localhost/token")
    monkeypatch.setenv("MARKET_AGENTOS_OAUTH_REDIRECT_URI", "")
    assert not Settings(_env_file=None).agentos_oauth_enabled

    monkeypatch.setenv("MARKET_OAUTH_FRONTEND_ORIGIN", "http://localhost:9002")
    monkeypatch.setenv("MARKET_AGENTOS_OAUTH_ENABLED", "true")
    local = f"http://127.0.0.1:8100{CALLBACK}"
    monkeypatch.setenv("MARKET_AGENTOS_OAUTH_REDIRECT_URI", local)
    assert Settings(_env_file=None).agentos_oauth_redirect_uri == local


def test_redaction_covers_oauth_and_presigned_request():
    raw = "/callback?code=private&state=private&oauth_session=private&X-Amz-Signature=private"
    assert "private" not in redact_sensitive_text(raw)


def test_redaction_covers_authorization_and_ambiguous_query_names():
    assert redact_sensitive_text("/authorize?state=private&scope=read") == "/authorize?state=***&scope=read"
    assert redact_sensitive_text("?state=published&code=200&limit=10") == "?state=***&code=***&limit=10"
