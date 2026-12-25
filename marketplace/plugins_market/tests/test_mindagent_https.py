# Copyright (c) Huawei Technologies Co., Ltd. 2026. All rights reserved.

"""一体机双入口、OAuth 事务与签名隔离。"""

import asyncio
from ipaddress import ip_address
from urllib.parse import parse_qs, urlsplit
from unittest.mock import patch

import httpx
import pytest
from fastapi import FastAPI, Request
from fastapi.testclient import TestClient
from pydantic import ValidationError

from plugins_market.core import session_store
from plugins_market.core.config import Settings, settings
from plugins_market.core.http_error_logging import register_exception_handlers
from plugins_market.core.log_redaction import redact_sensitive_text
from plugins_market.core.mindagent_transport import MindAgentTransportMiddleware, current_transport
from plugins_market.core.oauth_session_store import _MemoryOAuthStore
from plugins_market.core.s3_storage_client import S3StorageClient, S3StorageConfig
from plugins_market.routers import oauth_provider as oauth

PEER = ("192.0.2.4", 31212)
HEADER = "X-MindAgent-Legacy-Transport"
START = "/api/v1/auth/oauth/agentos"
CALLBACK = START + "/callback"
ORIGINS = {"http": "http://hub.example:8098", "https": "https://hub.example:8097"}
PUBLIC = "https://files.example:9443"
INTERNAL = "http://minio.example:8099"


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
    monkeypatch.setattr(settings, "agentos_oauth_redirect_uri", ORIGINS["https"] + CALLBACK)
    monkeypatch.setattr(settings, "agentos_oauth_legacy_redirect_uri", ORIGINS["http"] + CALLBACK)
    monkeypatch.setattr(settings, "oauth_frontend_origin", ORIGINS["https"] + "/hub")
    monkeypatch.setattr(settings, "agentos_oauth_authorize_url", "https://manager.example/authorize")
    monkeypatch.setattr(settings, "agentos_oauth_token_url", "https://manager.example/token")
    monkeypatch.setattr(settings, "agentos_auth_user_api_url", "https://manager.example/userinfo")
    monkeypatch.setattr(settings, "s3_public_https_endpoint", PUBLIC)
    monkeypatch.setattr(settings, "ssl_cert_file", "")
    monkeypatch.setenv("MARKET_S3_ENDPOINT", INTERNAL)
    monkeypatch.setenv("MARKET_S3_ACCESS_KEY", "test-key")
    monkeypatch.setenv("MARKET_S3_SECRET_KEY", "test-secret")
    monkeypatch.setenv("MARKET_BUCKET_NAME", "test-bucket")
    app = FastAPI()
    app.include_router(oauth.router, prefix="/api/v1/auth")
    register_exception_handlers(app)
    app.add_middleware(MindAgentTransportMiddleware)

    @app.get("/transport")
    async def transport(request: Request):
        return [request.url.scheme, current_transport()]

    return app


def test_frontend_only_and_fail_closed(appliance, monkeypatch):
    headers = {HEADER: "http", "X-Forwarded-For": PEER[0]}
    for peer in (("192.0.2.5", 2000), (PEER[0], 0)):
        assert TestClient(appliance, client=peer).get("/transport", headers=headers).status_code == 403
    client = TestClient(appliance, client=PEER)
    for bad in ({"X-Forwarded-Proto": "http"}, {HEADER: "HTTP"}, [(HEADER, "http"), (HEADER, "http")]):
        assert client.get("/transport", headers=bad).json() == ["https", "https"]
    assert client.get("/transport", headers=headers).json() == ["http", "http"]
    monkeypatch.setattr(settings, "legacy_client_http_enabled", False)
    assert client.get(START + "/start", headers=headers).status_code == 403
    assert client.get(CALLBACK, headers=headers).status_code == 403
    assert client.get("/transport").json() == ["https", "https"]


def _start(client, scheme):
    result = client.get(START + "/start", headers={HEADER: scheme, "Host": "forged.example"})
    assert result.status_code == 302
    params = parse_qs(urlsplit(result.headers["location"]).query)
    assert params["redirect_uri"] == [ORIGINS[scheme] + CALLBACK]
    return params["state"][0]


def _callback(client, state, scheme):
    response = client.get(CALLBACK, params={"state": state, "code": "one-use"}, headers={HEADER: scheme})
    return response.headers["location"]


@pytest.mark.parametrize("scheme,other", [("http", "https"), ("https", "http")])
def test_state_ticket_and_session_are_bound(appliance, monkeypatch, scheme, other):
    exchanges = []

    async def exchange(self, url, *, data):
        assert url == settings.agentos_oauth_token_url
        exchanges.append(data["redirect_uri"])
        return httpx.Response(200, json={"access_token": "from-idp"})

    async def profile(provider, token):
        return {"id": "123", "login": "tester"}

    monkeypatch.setattr(httpx.AsyncClient, "post", exchange)
    monkeypatch.setattr(oauth, "fetch_oauth_user_profile", profile)
    client = TestClient(appliance, client=PEER, follow_redirects=False)
    state = _start(client, scheme)
    assert "SKILLHUB_OAUTH_STATE_INVALID" in _callback(client, state, other)
    assert not exchanges
    for target in (other, scheme):
        state = _start(client, scheme)
        login = _callback(client, state, scheme)
        assert login.startswith(ORIGINS[scheme] + "/hub/login?")
        assert exchanges[-1] == ORIGINS[scheme] + CALLBACK
        ticket = parse_qs(urlsplit(login).query)["oauth_session"][0]
        result = client.post(START + "/session", json={"session": ticket}, headers={HEADER: target})
        assert result.status_code == (200 if target == scheme else 400)
        replay = client.post(START + "/session", json={"session": ticket}, headers={HEADER: scheme})
        assert replay.status_code == 400
    assert ("; Secure" in result.headers["set-cookie"]) == (scheme == "https")
    assert "from-idp" not in result.text
    session_token = result.json()["data"]["access_token"]
    assert session_token == result.cookies[settings.session_cookie_name]
    client.cookies.clear()
    auth = {"Authorization": "Bearer " + session_token}
    assert client.get("/api/v1/auth/me", headers={**auth, HEADER: other}).status_code == 401
    assert client.get("/api/v1/auth/me", headers={**auth, HEADER: scheme}).status_code == 200
    # 旧客户端直接携带厂商 Bearer 时也不能跨入口复用或撤销已有会话。
    compat = {"Authorization": "Bearer from-idp", "X-OAuth-Provider": "agentos"}
    assert client.get("/api/v1/auth/me", headers={**compat, HEADER: other}).status_code == 401
    assert client.post("/api/v1/auth/logout", headers={**compat, HEADER: other}).status_code == 401
    assert client.get("/api/v1/auth/me", headers={**compat, HEADER: scheme}).status_code == 200


def test_upgrade_preserves_old_session_only_on_http(appliance, monkeypatch):
    with monkeypatch.context() as before:
        before.setattr(settings, "mindagent_frontend_ip", None)
        token, _ = session_store.create_session(user_id="1", login="a", name="A", provider="agentos")
    client = TestClient(appliance, client=PEER, headers={"Authorization": "Bearer " + token})
    assert client.get("/api/v1/auth/me").status_code == 401
    assert client.get("/api/v1/auth/me", headers={HEADER: "http"}).status_code == 200


def test_sign_before_download_without_mutating_s3(appliance):
    with patch.object(S3StorageClient, "_ensure_bucket_exists") as check:
        storage = S3StorageClient(S3StorageConfig())
        check.assert_called_once()

    @appliance.get("/url")
    async def presign():
        await asyncio.sleep(0)
        return storage.presigned_get_url("folder/a b.zip", expires_in=300, download_filename="a.zip")

    async def parallel():
        transport = httpx.ASGITransport(app=appliance, client=PEER)
        async with httpx.AsyncClient(transport=transport, base_url="http://backend") as client:
            return await asyncio.gather(*(client.get("/url", headers={HEADER: scheme})
                                          for scheme in ("http", "https") * 5))

    responses = asyncio.run(parallel())
    for i, response in enumerate(responses):
        expected = PUBLIC if i % 2 else INTERNAL
        url = response.json()
        assert url.startswith(expected + "/test-bucket/folder/a%20b.zip?")
        params = parse_qs(urlsplit(url).query)
        assert params["X-Amz-Expires"] == ["300"]
        assert params["X-Amz-SignedHeaders"] == ["host"]
        assert params["response-content-disposition"] == ['attachment; filename="a.zip"']
        assert params["X-Amz-Signature"]
    assert storage.s3_client.meta.endpoint_url == INTERNAL
    assert storage.presigned_get_url("key").startswith(PUBLIC)
    storage.close()


def test_no_minio_downgrade_or_obs_rewrite(appliance, monkeypatch):
    monkeypatch.setattr(settings, "s3_public_https_endpoint", "")
    with pytest.raises(ValueError, match="MARKET_S3_PUBLIC_HTTPS_ENDPOINT"):
        S3StorageConfig()
    monkeypatch.setenv("MARKET_S3_ENDPOINT", "https://obs.example")
    monkeypatch.setenv("MARKET_CREDENTIALS_MODE", "static")
    with patch.object(S3StorageClient, "_ensure_bucket_exists"):
        obs = S3StorageClient(S3StorageConfig("OBS"))
        assert obs.presigned_get_url("key").startswith("https://test-bucket.obs.example/")
    monkeypatch.setenv("MARKET_S3_SSL_VERIFY", "false")
    with pytest.raises(ValueError, match="MARKET_S3_SSL_VERIFY"):
        S3StorageConfig("OBS")


def test_invalid_deployment_is_rejected(monkeypatch):
    monkeypatch.setenv("LEGACY_CLIENT_HTTP_ENABLED", "false")
    with pytest.raises(ValidationError, match="MARKET_MINDAGENT_FRONTEND_IP"):
        Settings(_env_file=None)
    monkeypatch.setenv("MARKET_MINDAGENT_FRONTEND_IP", PEER[0])
    for invalid in ("http://other", "https://user@other", "https://other/path", "https://other?x=y"):
        monkeypatch.setenv("MARKET_S3_PUBLIC_HTTPS_ENDPOINT", invalid)
        with pytest.raises(ValidationError, match="MARKET_S3_PUBLIC_HTTPS_ENDPOINT"):
            Settings(_env_file=None)
    monkeypatch.setenv("MARKET_S3_PUBLIC_HTTPS_ENDPOINT", PUBLIC)
    assert Settings(_env_file=None).legacy_client_http_enabled is False


def test_original_install_without_new_configuration(monkeypatch):
    """原单入口和 skill-installer 均无新变量，不读取外部协议头。"""
    for key in ("MARKET_MINDAGENT_FRONTEND_IP", "LEGACY_CLIENT_HTTP_ENABLED",
                "MARKET_S3_PUBLIC_HTTPS_ENDPOINT", "MARKET_AGENTOS_OAUTH_LEGACY_REDIRECT_URI"):
        monkeypatch.delenv(key, raising=False)
    monkeypatch.setenv("MARKET_AGENTOS_OAUTH_ENABLED", "true")
    monkeypatch.setenv("MARKET_AGENTOS_OAUTH_REDIRECT_URI", ORIGINS["http"] + CALLBACK)
    original = Settings(_env_file=None)
    assert original.mindagent_frontend_ip is None
    assert original.legacy_client_http_enabled
    monkeypatch.setattr(settings, "agentos_oauth_redirect_uri", original.agentos_oauth_redirect_uri)
    assert current_transport() is None
    url = oauth._builtin_authorization_url(oauth.OAuthProvider.agentos, "state")
    assert parse_qs(urlsplit(url).query)["redirect_uri"] == [ORIGINS["http"] + CALLBACK]
    monkeypatch.setenv("MARKET_S3_ACCESS_KEY", "test")
    monkeypatch.setenv("MARKET_S3_SECRET_KEY", "test")
    with patch.object(S3StorageClient, "_ensure_bucket_exists"):
        for origin in (INTERNAL, "http://installer.example:8109"):
            monkeypatch.setenv("MARKET_S3_ENDPOINT", origin)
            storage = S3StorageClient(S3StorageConfig())
            assert storage.presigned_get_url("example.zip").startswith(origin + "/")
            storage.close()


def test_deployment_callback_allowlist(monkeypatch):
    monkeypatch.setenv("MARKET_MINDAGENT_FRONTEND_IP", PEER[0])
    monkeypatch.setenv("MARKET_AGENTOS_OAUTH_ENABLED", "true")
    monkeypatch.setenv("MARKET_AGENTOS_OAUTH_AUTHORIZE_URL", "https://idp.example/authorize")
    monkeypatch.setenv("MARKET_AGENTOS_OAUTH_TOKEN_URL", "https://idp.example/token")
    monkeypatch.setenv("MARKET_AGENTOS_AUTH_USER_API_URL", "https://idp.example/userinfo")
    monkeypatch.setenv("MARKET_OAUTH_FRONTEND_ORIGIN", ORIGINS["https"])
    monkeypatch.setenv("MARKET_AGENTOS_OAUTH_REDIRECT_URI", ORIGINS["https"] + CALLBACK)
    old = "MARKET_AGENTOS_OAUTH_LEGACY_REDIRECT_URI"
    monkeypatch.setenv(old, ORIGINS["http"] + CALLBACK)
    assert Settings(_env_file=None).legacy_client_http_enabled
    for invalid in ("http://other.example:8098" + CALLBACK, ORIGINS["http"] + "/other",
                    ORIGINS["https"] + CALLBACK, ORIGINS["http"] + CALLBACK + "?x=y"):
        monkeypatch.setenv(old, invalid)
        with pytest.raises(ValidationError):
            Settings(_env_file=None)
    monkeypatch.delenv(old)
    monkeypatch.setenv("LEGACY_CLIENT_HTTP_ENABLED", "false")
    assert not Settings(_env_file=None).legacy_client_http_enabled
    monkeypatch.setenv("MARKET_AGENTOS_OAUTH_TOKEN_URL", "http://idp.example/token")
    with pytest.raises(ValidationError):
        Settings(_env_file=None)


def test_redaction_covers_oauth_and_presigned_request():
    raw = "/callback?code=private&state=private&oauth_session=private&X-Amz-Signature=private"
    assert "private" not in redact_sensitive_text(raw)
