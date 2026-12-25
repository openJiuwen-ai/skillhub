# Copyright (c) Huawei Technologies Co., Ltd. 2026. All rights reserved.

"""共用前端端口时，只有 AgentOS 授权的 start 和 callback 识别入口。"""

from ipaddress import ip_address
from urllib.parse import parse_qs, urljoin, urlsplit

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

PEER = ("192.0.2.4", 31212)
HEADER = "X-Forwarded-Proto"
PREFIX = "/api/v1/auth/oauth/agentos"
START = f"{PREFIX}/start"
CALLBACK = f"{PREFIX}/callback"
SESSION = f"{PREFIX}/session"
ORIGINS = {"http": "http://hub.example:8098", "https": "https://hub.example:8097"}
CALLBACKS = {scheme: urljoin(origin, CALLBACK) for scheme, origin in ORIGINS.items()}
LOOPBACK = "http://127.0.0.1:12345/publish/oauth/callback"


@pytest.fixture
def appliance(monkeypatch):
    store = _MemoryOAuthStore()
    monkeypatch.setattr("plugins_market.core.http_error_logging.audit_failed_mutation", lambda *a, **kw: None)
    monkeypatch.setattr(session_store, "get_oauth_str_store", lambda: store)
    monkeypatch.setattr(oauth, "get_oauth_str_store", lambda: store)
    monkeypatch.setattr(settings, "mindagent_frontend_ip", ip_address(PEER[0]))
    monkeypatch.setattr(settings, "legacy_client_http_enabled", True)
    monkeypatch.setattr(settings, "agentos_oauth_enabled", True)
    monkeypatch.setattr(settings, "agentos_oauth_client_id", "skillhub")
    monkeypatch.setattr(settings, "agentos_oauth_redirect_uri", CALLBACKS["https"])
    monkeypatch.setattr(settings, "agentos_oauth_legacy_redirect_uri", CALLBACKS["http"])
    monkeypatch.setattr(settings, "oauth_frontend_origin", urljoin(ORIGINS["https"], "/hub"))
    monkeypatch.setattr(settings, "agentos_oauth_authorize_url", "https://manager.example/authorize")
    monkeypatch.setattr(settings, "agentos_oauth_token_url", "https://manager.example/token")
    monkeypatch.setattr(settings, "agentos_auth_user_api_url", "https://manager.example/userinfo")
    app = FastAPI()
    app.include_router(oauth.router, prefix="/api/v1/auth")
    register_exception_handlers(app)
    return app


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


def _start(client, scheme):
    response = client.get(
        START,
        headers={HEADER: scheme, "Host": "ignored.example"},
        params={"redirect_to": LOOPBACK, "redirect_uri": "https://ignored.example/callback"},
    )
    assert response.status_code == 302
    params = parse_qs(urlsplit(response.headers["location"]).query)
    assert params["redirect_uri"] == [CALLBACKS[scheme]]
    return params["state"][0]


def _callback(client, state, scheme):
    response = client.get(CALLBACK, params={"state": state, "code": "one-use"}, headers={HEADER: scheme})
    assert response.status_code == 302
    return response.headers["location"]


def test_interleaved_grants_and_original_session_exchange(appliance, exchanges):
    client = TestClient(appliance, client=PEER, follow_redirects=False)
    states = {scheme: _start(client, scheme) for scheme in ("http", "https")}
    assert states["http"] != states["https"]
    for scheme in ("https", "http"):
        url = urlsplit(_callback(client, states[scheme], scheme))
        assert url._replace(query="").geturl() == LOOPBACK
        assert exchanges[-1] == CALLBACKS[scheme]
        assert "SKILLHUB_OAUTH_STATE_INVALID" in _callback(client, states[scheme], scheme)
        ticket = parse_qs(url.query)["oauth_session"][0]
        # 兑换、身份恢复与登出继续使用原接口，无入口标记要求。
        body = {"session": ticket}
        result = client.post(SESSION, json=body)
        assert result.status_code == 200
        assert "from-idp" not in result.text
        assert client.post(SESSION, json=body).status_code == 400
        token = result.json()["data"]["access_token"]
        client.cookies.clear()
        auth = {"Authorization": "Bearer " + token}
        assert client.get("/api/v1/auth/me", headers=auth).status_code == 200
        assert client.post("/api/v1/auth/logout", headers=auth).status_code == 200
    assert len(exchanges) == 2


@pytest.mark.parametrize("scheme,other", [("http", "https"), ("https", "http")])
def test_mismatched_callback_consumes_state(appliance, exchanges, scheme, other):
    client = TestClient(appliance, client=PEER, follow_redirects=False)
    state = _start(client, scheme)
    for incoming in (other, scheme):
        assert "SKILLHUB_OAUTH_STATE_INVALID" in _callback(client, state, incoming)
    assert not exchanges


@pytest.mark.parametrize("peer,headers", [
    (("192.0.2.5", 2000), {HEADER: "https", "X-Forwarded-For": PEER[0]}),
    ((PEER[0], 0), {HEADER: "http"}),
    (PEER, {}),
    (PEER, {HEADER: "unknown"}),
    (PEER, {HEADER: "https, http"}),
    (PEER, [(HEADER, "https"), (HEADER, "https")]),
    (PEER, [(HEADER, "http"), (HEADER, "https")]),
])
def test_unconfirmed_frontend_or_protocol_is_rejected(appliance, exchanges, peer, headers):
    trusted = TestClient(appliance, client=PEER, follow_redirects=False)
    state = _start(trusted, "https")
    client = TestClient(appliance, client=peer, follow_redirects=False)
    assert client.get(START, headers=headers).status_code == 403
    result = client.get(CALLBACK, params={"code": "test", "state": state}, headers=headers)
    assert result.status_code == 403
    assert not exchanges


def test_disable_http_keeps_https_and_existing_sessions(appliance, exchanges, monkeypatch):
    client = TestClient(appliance, client=PEER, follow_redirects=False)
    http_state = _start(client, "http")
    https_state = _start(client, "https")
    token, _ = session_store.create_session(user_id="1", login="a", name="A", provider="agentos")
    monkeypatch.setattr(settings, "legacy_client_http_enabled", False)
    assert client.get(START, headers={HEADER: "http"}).status_code == 403
    result = client.get(CALLBACK, params={"state": http_state, "code": "one-use"}, headers={HEADER: "http"})
    assert result.status_code == 403
    assert "SKILLHUB_OAUTH_STATE_INVALID" in _callback(client, http_state, "https")
    assert "oauth_session=" in _callback(client, https_state, "https")
    assert "oauth_session=" in _callback(client, _start(client, "https"), "https")
    assert exchanges == [CALLBACKS["https"]] * 2
    assert client.get("/api/v1/auth/me", headers={"Authorization": "Bearer " + token}).status_code == 200


def test_unbound_or_changed_callback_cannot_exchange(appliance, exchanges, monkeypatch):
    client = TestClient(appliance, client=PEER, follow_redirects=False)
    with monkeypatch.context() as old:
        old.setattr(settings, "mindagent_frontend_ip", None)
        before = _start(client, "https")
    changed = _start(client, "https")
    monkeypatch.setattr(settings, "agentos_oauth_redirect_uri", urljoin("https://hub.example:9443", CALLBACK))
    for state in (before, changed):
        assert "SKILLHUB_OAUTH_STATE_INVALID" in _callback(client, state, "https")
    assert not exchanges


def test_standalone_uses_original_callback_and_browser_target(appliance, exchanges, monkeypatch):
    monkeypatch.setattr(settings, "mindagent_frontend_ip", None)
    monkeypatch.setattr(settings, "agentos_oauth_redirect_uri", CALLBACKS["http"])
    client = TestClient(appliance, follow_redirects=False)
    result = client.get(START, headers={HEADER: "https"})
    params = parse_qs(urlsplit(result.headers["location"]).query)
    assert params["redirect_uri"] == [CALLBACKS["http"]]
    result = client.get(CALLBACK, params={"state": params["state"][0], "code": "one-use"})
    assert result.headers["location"].startswith(f"{settings.oauth_frontend_origin}/login?")
    assert exchanges == [CALLBACKS["http"]]


def test_deployment_validates_only_appliance_callbacks(monkeypatch):
    monkeypatch.setenv("MARKET_AGENTOS_OAUTH_ENABLED", "true")
    monkeypatch.setenv("MARKET_AGENTOS_OAUTH_REDIRECT_URI", urljoin("https://hub.example:9443", CALLBACK))
    legacy = "MARKET_AGENTOS_OAUTH_LEGACY_REDIRECT_URI"
    monkeypatch.setenv(legacy, CALLBACKS["http"])
    with pytest.raises(ValidationError, match="MARKET_MINDAGENT_FRONTEND_IP"):
        Settings(_env_file=None)
    monkeypatch.setenv("MARKET_MINDAGENT_FRONTEND_IP", PEER[0])
    assert Settings(_env_file=None).legacy_client_http_enabled
    for invalid in (
        "", urljoin("http://other.example", CALLBACK), urljoin("http://*.example", CALLBACK),
        urljoin(ORIGINS["http"], "/other"), CALLBACKS["https"], f"{CALLBACKS['http']}?x=y",
        urljoin("http://name@hub.example", CALLBACK), urljoin("http://hub.example:0", CALLBACK),
        urljoin("http://hub.example:", CALLBACK),
    ):
        monkeypatch.setenv(legacy, invalid)
        with pytest.raises(ValidationError):
            Settings(_env_file=None)
    monkeypatch.delenv(legacy)
    monkeypatch.setenv("LEGACY_CLIENT_HTTP_ENABLED", "false")
    assert not Settings(_env_file=None).legacy_client_http_enabled
    monkeypatch.setenv("MARKET_AGENTOS_OAUTH_REDIRECT_URI", CALLBACKS["http"])
    with pytest.raises(ValidationError):
        Settings(_env_file=None)


def test_redaction_covers_oauth_and_presigned_request():
    raw = "/callback?code=private&state=private&oauth_session=private&X-Amz-Signature=private"
    assert "private" not in redact_sensitive_text(raw)
