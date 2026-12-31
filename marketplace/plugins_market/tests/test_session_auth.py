# Copyright (c) Huawei Technologies Co., Ltd. 2026. All rights reserved.

"""服务端会话层测试：签发 / 校验 / 登出 / 过期 / CSRF / legacy Bearer 开关。"""

from __future__ import annotations

import base64
import json
from types import SimpleNamespace

import pytest
from fastapi import Depends, FastAPI, HTTPException
from fastapi.testclient import TestClient
from pydantic import ValidationError

from plugins_market.core import session_crypto, session_store
from plugins_market.core import auth as core_auth
from plugins_market.core.auth import (
    AuthContext,
    require_auth,
    resolve_viewer_context,
    validate_session_csrf,
)
from plugins_market.core.config import Settings, settings
from plugins_market.core.http_error_logging import register_exception_handlers
from plugins_market.core.oauth_session_store import _MemoryOAuthStore
from plugins_market.core.rate_limit import reset_provider_token_verify_budget
from plugins_market.core.session_crypto import SessionCryptoError
from plugins_market.routers import oauth_provider as oauth_routes
from plugins_market.services.groups import viewer_context_for_auth


@pytest.fixture(autouse=True)
def _reset_provider_token_verify_budget():
    """厂商 token 外呼预算是进程级计数，逐用例清零避免相互影响。"""
    reset_provider_token_verify_budget()


def _memory_store(monkeypatch):
    store = _MemoryOAuthStore()
    monkeypatch.setattr(session_store, "get_oauth_str_store", lambda: store)
    monkeypatch.setattr(oauth_routes, "get_oauth_str_store", lambda: store)
    return store


def _auth_router_app() -> FastAPI:
    app = FastAPI()
    app.include_router(oauth_routes.router, prefix="/api/v1/auth")
    register_exception_handlers(app)
    return app


def _auth_app() -> FastAPI:
    app = FastAPI()

    @app.get("/protected")
    async def protected(auth: AuthContext = Depends(require_auth)):
        return {"user_id": auth.acting_user_id, "name": auth.acting_user_name}

    @app.post("/mutate")
    async def mutate(auth: AuthContext = Depends(require_auth)):
        return {"user_id": auth.acting_user_id}

    return app


def _create(monkeypatch, *, provider="agentos", token="third-party-token"):
    _memory_store(monkeypatch)
    session_token, csrf = session_store.create_session(
        user_id="u-1",
        login="alice",
        name="Alice",
        provider=provider,
        provider_token=token,
    )
    return session_token, csrf


def test_create_get_delete_session(monkeypatch):
    token, csrf = _create(monkeypatch)
    record = session_store.get_session(token)
    assert record is not None
    assert record["user_id"] == "u-1"
    assert record["login"] == "alice"
    assert record["provider"] == "agentos"
    # 无主密钥时 SecurityUtils 原样返回，测试环境仍能拿到 provider token。
    assert record["provider_token"] == "third-party-token"
    assert record["csrf"] == csrf

    session_store.delete_session(token)
    assert session_store.get_session(token) is None


def test_absolute_ttl_expires_session(monkeypatch):
    monkeypatch.setattr(settings, "session_ttl_seconds", 10)
    monkeypatch.setattr(settings, "session_idle_seconds", 3600)
    _memory_store(monkeypatch)
    base = 1_000_000

    monkeypatch.setattr(session_store, "_now", lambda: base)
    token, _ = session_store.create_session(
        user_id="u", login="alice", name="Alice", provider="agentos"
    )
    assert session_store.get_session(token) is not None

    monkeypatch.setattr(session_store, "_now", lambda: base + 11)
    assert session_store.get_session(token) is None


def test_idle_timeout_expires_session(monkeypatch):
    monkeypatch.setattr(settings, "session_ttl_seconds", 3600)
    monkeypatch.setattr(settings, "session_idle_seconds", 60)
    _memory_store(monkeypatch)
    base = 2_000_000

    monkeypatch.setattr(session_store, "_now", lambda: base)
    token, _ = session_store.create_session(
        user_id="u", login="alice", name="Alice", provider="agentos"
    )

    monkeypatch.setattr(session_store, "_now", lambda: base + 61)
    assert session_store.get_session(token) is None


def test_require_auth_accepts_cookie_and_session_bearer(monkeypatch):
    token, _ = _create(monkeypatch)
    client = TestClient(_auth_app())

    client.cookies.set(settings.session_cookie_name, token)
    res = client.get("/protected")
    assert res.status_code == 200
    assert res.json()["user_id"] == "u-1"

    client.cookies.clear()
    res = client.get("/protected", headers={"Authorization": f"Bearer {token}"})
    assert res.status_code == 200
    assert res.json()["user_id"] == "u-1"


def test_cookie_write_requires_csrf(monkeypatch):
    token, csrf = _create(monkeypatch)
    client = TestClient(_auth_app())
    client.cookies.set(settings.session_cookie_name, token)

    assert client.post("/mutate").status_code == 403
    assert client.post("/mutate", headers={"X-CSRF-Token": "wrong"}).status_code == 403
    assert client.post("/mutate", headers={"X-CSRF-Token": csrf}).status_code == 200


def test_session_bearer_does_not_require_csrf(monkeypatch):
    token, _ = _create(monkeypatch)
    client = TestClient(_auth_app())
    res = client.post("/mutate", headers={"Authorization": f"Bearer {token}"})
    assert res.status_code == 200


def test_legacy_third_party_bearer_disabled_by_default(monkeypatch):
    _memory_store(monkeypatch)

    async def _reject(token, provider):
        raise HTTPException(status_code=401, detail={"message": "invalid"})

    import plugins_market.core.auth as auth_module

    monkeypatch.setattr(auth_module, "get_oauth_user_id_and_login", _reject)
    client = TestClient(_auth_app())
    res = client.get("/protected", headers={"Authorization": "Bearer raw-provider-token"})
    assert res.status_code == 401


def test_compat_provider_bearer_maps_to_session_when_legacy_disabled(monkeypatch):
    _memory_store(monkeypatch)
    monkeypatch.setattr(settings, "legacy_oauth_bearer_enabled", False)

    async def _fake_identity(token, provider):
        assert token == "raw-provider-token"
        assert provider == "gitcode"
        return ("compat-user", "compat-login")

    import plugins_market.core.auth as auth_module

    monkeypatch.setattr(auth_module, "get_oauth_user_id_and_login", _fake_identity)
    client = TestClient(_auth_app())
    res = client.get("/protected", headers={"Authorization": "Bearer raw-provider-token"})
    assert res.status_code == 200
    assert res.json()["user_id"] == "compat-user"
    reused = client.get("/protected", headers={"Authorization": "Bearer raw-provider-token"})
    assert reused.status_code == 200
    assert reused.json()["user_id"] == "compat-user"


async def _compat_identity(token, provider):
    return ("compat-user", "compat-login")


def _rejecting_vendor(calls: list):
    """返回记录调用次数并判定 token 无效的厂商 userinfo 桩。"""

    async def _reject(token, provider):
        calls.append(token)
        raise HTTPException(status_code=401, detail={"message": "invalid"})

    return _reject


def test_repeated_forged_provider_bearer_calls_vendor_once(monkeypatch):
    """同一伪造厂商 Bearer 反复请求只外呼厂商一次（短时负缓存）。"""
    _memory_store(monkeypatch)
    vendor_calls: list = []
    monkeypatch.setattr(core_auth, "get_oauth_user_id_and_login", _rejecting_vendor(vendor_calls))
    client = TestClient(_auth_app())
    for _ in range(5):
        res = client.get("/protected", headers={"Authorization": "Bearer forged-token"})
        assert res.status_code == 401
    assert len(vendor_calls) == 1


def test_provider_token_verify_budget_returns_429(monkeypatch):
    """来源的外呼预算耗尽后返回 429 且不再外呼厂商，兼容映射与 /auth/token 共用预算。"""
    _memory_store(monkeypatch)
    monkeypatch.setattr(settings, "session_provider_token_verify_per_minute", 2)
    vendor_calls: list = []
    monkeypatch.setattr(core_auth, "get_oauth_user_id_and_login", _rejecting_vendor(vendor_calls))
    client = TestClient(_auth_app())
    headers = [{"Authorization": f"Bearer forged-{index}"} for index in range(3)]
    assert client.get("/protected", headers=headers[0]).status_code == 401
    assert client.get("/protected", headers=headers[1]).status_code == 401

    over_budget = client.get("/protected", headers=headers[2])
    assert over_budget.status_code == 429
    assert over_budget.json()["detail"]["error"] == "rate_limited"
    exchange = TestClient(_auth_router_app()).post("/api/v1/auth/token", headers=headers[2])
    assert exchange.status_code == 429
    assert len(vendor_calls) == 2


def test_token_exchange_retry_with_explicit_provider_after_default_rejected(monkeypatch):
    """同一 token 按默认厂商失败后，显式指定其它厂商重试仍会外呼（新版 Swarm 的 GitHub PAT）。"""
    _memory_store(monkeypatch)

    async def _profile(prov, token):
        return {"id": "gh-user", "login": "gh-login"} if prov == "github" else None

    monkeypatch.setattr(oauth_routes, "fetch_oauth_user_profile", _profile)
    client = TestClient(_auth_router_app())
    headers = {"Authorization": "Bearer github-pat"}
    assert client.post("/api/v1/auth/token", headers=headers).status_code == 401

    retried = client.post(
        "/api/v1/auth/token", headers={**headers, "X-OAuth-Provider": "github"}
    )
    assert retried.status_code == 200
    assert retried.json()["data"]["token"].startswith("skhub_sess_")


def test_legacy_third_party_bearer_can_be_enabled(monkeypatch):
    _memory_store(monkeypatch)
    monkeypatch.setattr(settings, "legacy_oauth_bearer_enabled", True)

    async def _fake_identity(token, provider):
        assert token == "raw-provider-token"
        assert provider == "gitcode"
        return ("legacy-user", "legacy-login")

    # 直接替换 auth 模块中的函数，避免真实厂商请求。
    import plugins_market.core.auth as auth_module

    monkeypatch.setattr(auth_module, "get_oauth_user_id_and_login", _fake_identity)

    client = TestClient(_auth_app())
    res = client.get("/protected", headers={"Authorization": "Bearer raw-provider-token"})
    assert res.status_code == 200
    assert res.json()["user_id"] == "legacy-user"


def test_session_exchange_sets_http_only_cookie_and_returns_session_token_without_origin(
    monkeypatch,
):
    store = _memory_store(monkeypatch)
    monkeypatch.setattr(oauth_routes, "_assert_oauth_ready", lambda provider: None)
    provider = oauth_routes.resolve_oauth_provider("agentos")
    store.set_ex(
        oauth_routes.pending_key(provider, "pending-1"),
        '{"provider":"agentos","access_token":"third-party-token",'
        '"token_type":"bearer","user":{"id":"u-1","name":"Alice","login":"alice"}}',
        60,
    )

    app = FastAPI()
    app.include_router(oauth_routes.router, prefix="/api/v1/auth")
    client = TestClient(app)

    res = client.post(
        "/api/v1/auth/oauth/agentos/session", json={"session": "pending-1"}
    )
    assert res.status_code == 200
    body = res.json()
    assert body["data"]["provider"] == "agentos"
    assert body["data"]["user"]["id"] == "u-1"
    session_token = body["data"]["access_token"]
    assert session_token.startswith("skhub_sess_")
    assert body["data"]["token"] == session_token
    assert session_store.get_session(session_token)["user_id"] == "u-1"

    set_cookie = res.headers.get_list("set-cookie")
    joined = "\n".join(set_cookie).lower()
    assert settings.session_cookie_name in joined
    assert "httponly" in joined
    assert "samesite=lax" in joined
    assert settings.session_csrf_cookie_name in joined
    # 厂商 token 不得出现在响应 body。
    assert "third-party-token" not in res.text


def test_browser_session_exchange_omits_body_token_when_origin_present(monkeypatch):
    store = _memory_store(monkeypatch)
    monkeypatch.setattr(oauth_routes, "_assert_oauth_ready", lambda provider: None)
    provider = oauth_routes.resolve_oauth_provider("agentos")
    store.set_ex(
        oauth_routes.pending_key(provider, "pending-origin"),
        '{"provider":"agentos","access_token":"third-party-token",'
        '"token_type":"bearer","user":{"id":"u-1","name":"Alice","login":"alice"}}',
        60,
    )
    client = TestClient(_auth_router_app())
    res = client.post(
        "/api/v1/auth/oauth/agentos/session",
        json={"session": "pending-origin"},
        headers={"Origin": "https://agentichub.openjiuwen.com"},
    )
    assert res.status_code == 200
    assert "access_token" not in res.json()["data"]
    assert "third-party-token" not in res.text
    assert "skhub_sess_" not in res.text


def test_me_returns_session_user_and_provider(monkeypatch):
    token, _ = _create(monkeypatch)
    app = FastAPI()
    app.include_router(oauth_routes.router, prefix="/api/v1/auth")
    client = TestClient(app)
    client.cookies.set(settings.session_cookie_name, token)

    res = client.get("/api/v1/auth/me")
    assert res.status_code == 200
    data = res.json()["data"]
    assert data["id"] == "u-1"
    assert data["login"] == "alice"
    assert data["provider"] == "agentos"


def test_logout_invalidates_session_and_clears_cookie(monkeypatch):
    token, _ = _create(monkeypatch)
    app = FastAPI()
    app.include_router(oauth_routes.router, prefix="/api/v1/auth")
    client = TestClient(app)
    client.cookies.set(settings.session_cookie_name, token)

    res = client.post("/api/v1/auth/logout")
    assert res.status_code == 200
    assert session_store.get_session(token) is None
    # 登出后旧 Cookie 再访问 /me 必须 401。
    res = client.get("/api/v1/auth/me")
    assert res.status_code == 401


def test_token_exchange_returns_session_bearer(monkeypatch):
    _memory_store(monkeypatch)

    async def _fake_profile(prov, token):
        assert prov == "gitcode"
        assert token == "third-party-token"
        return {"id": "u-9", "login": "bob", "name": "Bob"}

    monkeypatch.setattr(oauth_routes, "fetch_oauth_user_profile", _fake_profile)

    app = FastAPI()
    app.include_router(oauth_routes.router, prefix="/api/v1/auth")
    client = TestClient(app)
    res = client.post(
        "/api/v1/auth/token",
        headers={"Authorization": "Bearer third-party-token"},
    )
    assert res.status_code == 200
    data = res.json()["data"]
    assert data["token"].startswith("skhub_sess_")
    assert data["user"]["login"] == "bob"

    # 换来的 token 可作为 Bearer 访问受保护接口。
    auth_res = TestClient(_auth_app()).get(
        "/protected", headers={"Authorization": f"Bearer {data['token']}"}
    )
    assert auth_res.status_code == 200
    assert auth_res.json()["user_id"] == "u-9"


def test_non_ascii_csrf_header_is_403_not_500(monkeypatch):
    """compare_digest(str) 不支持非 ASCII；应返回 403 而非 TypeError -> 500。"""
    request = SimpleNamespace(
        method="POST", headers={"X-CSRF-Token": "非ASCII令牌"}
    )
    with pytest.raises(HTTPException) as exc_info:
        validate_session_csrf(request, {"csrf": "ascii-token"})
    assert exc_info.value.status_code == 403


def test_active_session_not_kicked_when_idle_shorter_than_throttle(monkeypatch):
    """idle=120s 时续期阈值应为 60s：持续活跃的会话不能被 300s 硬编码踢掉。"""
    monkeypatch.setattr(settings, "session_ttl_seconds", 3600)
    monkeypatch.setattr(settings, "session_idle_seconds", 120)
    _memory_store(monkeypatch)
    base = 3_000_000

    monkeypatch.setattr(session_store, "_now", lambda: base)
    token, _ = session_store.create_session(
        user_id="u", login="alice", name="Alice", provider="agentos"
    )

    # 70s 后访问：超过 idle//2=60 的续期阈值，应刷新 last_seen。
    monkeypatch.setattr(session_store, "_now", lambda: base + 70)
    assert session_store.get_session(token) is not None

    # 再 70s：距上次活跃 70s < idle 120s，持续活跃不应过期。
    monkeypatch.setattr(session_store, "_now", lambda: base + 140)
    assert session_store.get_session(token) is not None


def test_invalid_session_seconds_fails_fast(monkeypatch):
    """配置写错应 fail-fast，而不是静默退化成 1 秒。"""
    monkeypatch.setenv("MARKET_SESSION_TTL_SECONDS", "not-a-number")
    with pytest.raises(ValidationError):
        Settings(_env_file=None)


def _session_exchange_response(monkeypatch, *, scheme: str):
    store = _memory_store(monkeypatch)
    monkeypatch.setattr(
        "plugins_market.routers.oauth_provider._assert_oauth_ready",
        lambda provider: None,
    )
    provider = oauth_routes.resolve_oauth_provider("agentos")
    store.set_ex(
        oauth_routes.pending_key(provider, "pending-sec"),
        '{"provider":"agentos","access_token":"third-party-token",'
        '"token_type":"bearer","user":{"id":"u-1","name":"Alice","login":"alice"}}',
        60,
    )
    app = FastAPI()
    app.include_router(oauth_routes.router, prefix="/api/v1/auth")
    client = TestClient(app, base_url=f"{scheme}://testserver")
    return client.post(
        "/api/v1/auth/oauth/agentos/session", json={"session": "pending-sec"}
    )


@pytest.mark.parametrize(
    ("mode", "scheme", "expected_secure"),
    [
        ("auto", "http", False),
        ("auto", "https", True),
        ("true", "http", True),
        ("false", "https", False),
    ],
)
def test_session_cookie_secure_is_configurable(
    monkeypatch, mode, scheme, expected_secure
):
    monkeypatch.setattr(settings, "session_cookie_secure", mode)
    res = _session_exchange_response(monkeypatch, scheme=scheme)
    assert res.status_code == 200
    lines = res.headers.get_list("set-cookie")
    prefix = f"{settings.session_cookie_name}=".lower()
    session_line = next(line for line in lines if line.lower().startswith(prefix))
    assert ("secure" in session_line.lower()) is expected_secure


def test_provider_token_encrypted_with_auto_local_key_and_reused_after_restart(
    monkeypatch, tmp_path
):
    """未配置主密钥时自动生成本地密钥：落密文，重启（清缓存）复用同一密钥。"""
    monkeypatch.delenv("SERVER_AES_MASTER_KEY", raising=False)
    key_path = tmp_path / "session_master_key"
    monkeypatch.setattr(settings, "session_master_key_file", str(key_path))
    session_crypto.reset_session_crypto_cache()
    store = _memory_store(monkeypatch)

    token, _ = session_store.create_session(
        user_id="u-1", login="alice", name="Alice", provider="agentos",
        provider_token="secret-provider-token",
    )
    assert key_path.is_file()
    raw = json.loads(store.get(session_store.session_key(token)))
    assert raw["provider_token"] != "secret-provider-token"

    # 模拟重启：清空进程内缓存后仍从同一密钥文件解密既有会话。
    session_crypto.reset_session_crypto_cache()
    assert (
        session_store.get_session(token)["provider_token"] == "secret-provider-token"
    )


def test_key_file_unwritable_fails_closed(monkeypatch, tmp_path):
    monkeypatch.delenv("SERVER_AES_MASTER_KEY", raising=False)
    blocker = tmp_path / "blocker"
    blocker.write_text("not a directory", encoding="utf-8")
    monkeypatch.setattr(settings, "session_master_key_file", str(blocker / "key"))
    session_crypto.reset_session_crypto_cache()
    _memory_store(monkeypatch)

    with pytest.raises(SessionCryptoError):
        session_store.create_session(
            user_id="u-1", login="alice", name="Alice", provider="agentos",
            provider_token="secret-provider-token",
        )


def test_kms_mode_resolves_root_key_via_security_utils(monkeypatch):
    """KMS 密文形态的主密钥经 SecurityUtils 解出根密钥，登录链路可用。

    回归背景（2026-12-19 现网登录 503）：KMS 部署中 ``SERVER_AES_MASTER_KEY``
    存 KMS 加密的根密钥密文（Base64 解码后远长于 32 字节），旧实现按裸密钥
    解析必抛 ``SessionCryptoError``，导致每次登录 503「会话加密不可用」。
    """
    root_key = b"k" * 32
    # hkdf_drive 是静态方法且与 KMS 解耦，直接沿用真实现，fake 只接管根密钥解析。
    real_hkdf_drive = session_crypto.SecurityUtils.hkdf_drive
    cleared = {"n": 0}

    class _FakeKMSUtils:
        hkdf_drive = staticmethod(real_hkdf_drive)

        @staticmethod
        def get_initialized_master_key():
            return root_key

        @staticmethod
        def clear_sensitive_state():
            cleared["n"] += 1

    monkeypatch.setattr(session_crypto, "SecurityUtils", _FakeKMSUtils)
    monkeypatch.setenv("HUAWEICLOUD_KMS_ENABLED", "true")
    monkeypatch.setenv("SERVER_AES_MASTER_KEY", base64.b64encode(b"c" * 64).decode())
    session_crypto.reset_session_crypto_cache()
    _memory_store(monkeypatch)

    assert session_crypto.ensure_session_master_key() == root_key
    token, _ = session_store.create_session(
        user_id="u-1", login="alice", name="Alice", provider="agentos",
        provider_token="secret-provider-token",
    )
    assert session_store.get_session(token)["provider_token"] == "secret-provider-token"
    # 解析成功后 best-effort 清理敏感状态（检视 P3 覆盖）。
    assert cleared["n"] >= 1


def test_kms_mode_security_utils_failure_fails_closed(monkeypatch):
    """KMS 解密失败（网络/凭据/密文损坏）转 SessionCryptoError，登录 fail-closed。"""

    class _BrokenKMSUtils:
        def __init__(self):
            # 模拟 KMS 网络/凭据损坏：SecurityUtils 构造期即失败。
            self._broken = True
            raise ValueError("kms unavailable")

    monkeypatch.setattr(session_crypto, "SecurityUtils", _BrokenKMSUtils)
    monkeypatch.setenv("HUAWEICLOUD_KMS_ENABLED", "true")
    monkeypatch.setenv("SERVER_AES_MASTER_KEY", base64.b64encode(b"c" * 64).decode())
    session_crypto.reset_session_crypto_cache()
    _memory_store(monkeypatch)

    with pytest.raises(SessionCryptoError):
        session_store.create_session(
            user_id="u-1", login="alice", name="Alice", provider="agentos",
            provider_token="secret-provider-token",
        )


def test_kms_failure_negative_cache_skips_repeat_resolution(monkeypatch):
    """KMS 解析失败后短 TTL 负缓存：窗口内重试快速失败，不再发起 KMS 解析。

    回归背景（检视 P2）：KMS 网络黑洞时单次解析可达数十秒，若每次请求都
    重新解析（且在进程锁内串行），会把「登录 503」放大为会话层整体不可用。
    """
    calls = {"n": 0}

    class _BrokenKMSUtils:
        def __init__(self):
            self._broken = True
            calls["n"] += 1
            raise ValueError("kms unavailable")

    monkeypatch.setattr(session_crypto, "SecurityUtils", _BrokenKMSUtils)
    monkeypatch.setenv("HUAWEICLOUD_KMS_ENABLED", "true")
    monkeypatch.setenv("SERVER_AES_MASTER_KEY", base64.b64encode(b"c" * 64).decode())
    session_crypto.reset_session_crypto_cache()
    _memory_store(monkeypatch)

    with pytest.raises(SessionCryptoError):
        session_crypto.ensure_session_master_key()
    with pytest.raises(SessionCryptoError):
        session_crypto.ensure_session_master_key()
    # 第二次由负缓存快速失败，未再次实例化 SecurityUtils（未再发起 KMS 远程解析）。
    assert calls["n"] == 1


def test_cached_key_hit_returns_without_re_resolution(monkeypatch):
    """缓存命中走无锁快路径：重复调用不再次解析（KMS 解析计数恒为 1）。"""
    calls = {"n": 0}

    class _CountingKMSUtils:
        """按解析次数计数的桩：断言重复调用不再触发 KMS 远程解析。"""

        @staticmethod
        def get_initialized_master_key():
            calls["n"] += 1
            return b"k" * 32

        @staticmethod
        def clear_sensitive_state():
            pass

    monkeypatch.setattr(session_crypto, "SecurityUtils", _CountingKMSUtils)
    monkeypatch.setenv("HUAWEICLOUD_KMS_ENABLED", "true")
    monkeypatch.setenv("SERVER_AES_MASTER_KEY", base64.b64encode(b"c" * 64).decode())
    session_crypto.reset_session_crypto_cache()

    first = session_crypto.ensure_session_master_key()
    second = session_crypto.ensure_session_master_key()
    assert first == second == b"k" * 32
    assert calls["n"] == 1


def test_kms_mode_rejects_wrong_length_root_key(monkeypatch):
    """KMS 解出的根密钥长度不符时 fail-closed（长度校验分支，检视 P3 覆盖）。"""

    class _BadLenKMSUtils:
        """返回长度不符根密钥的桩：覆盖 KMS 解析的长度校验分支。"""

        @staticmethod
        def get_initialized_master_key():
            return b"short"

        @staticmethod
        def clear_sensitive_state():
            pass

    monkeypatch.setattr(session_crypto, "SecurityUtils", _BadLenKMSUtils)
    monkeypatch.setenv("HUAWEICLOUD_KMS_ENABLED", "true")
    monkeypatch.setenv("SERVER_AES_MASTER_KEY", base64.b64encode(b"c" * 64).decode())
    session_crypto.reset_session_crypto_cache()

    with pytest.raises(SessionCryptoError):
        session_crypto.ensure_session_master_key()


def test_non_kms_mode_rejects_ciphertext_form_unchanged(monkeypatch):
    """非 KMS 模式对密文形态的严格校验保持不变（不因 KMS 分支而放宽）。"""
    monkeypatch.delenv("HUAWEICLOUD_KMS_ENABLED", raising=False)
    monkeypatch.setenv("SERVER_AES_MASTER_KEY", base64.b64encode(b"c" * 64).decode())
    session_crypto.reset_session_crypto_cache()

    with pytest.raises(SessionCryptoError):
        session_crypto.ensure_session_master_key()


def test_create_session_rejects_plaintext_ciphertext(monkeypatch):
    _memory_store(monkeypatch)
    monkeypatch.setattr(session_store, "encrypt_session_value", lambda value: value)
    with pytest.raises(SessionCryptoError):
        session_store.create_session(
            user_id="u-1", login="alice", name="Alice", provider="agentos",
            provider_token="secret-provider-token",
        )


def test_token_exchange_is_idempotent_for_same_provider_token(monkeypatch):
    _memory_store(monkeypatch)

    async def _fake_profile(prov, token):
        assert token == "third-party-token"
        return {"id": "u-9", "login": "bob", "name": "Bob"}

    monkeypatch.setattr(oauth_routes, "fetch_oauth_user_profile", _fake_profile)
    client = TestClient(_auth_router_app())
    headers = {"Authorization": "Bearer third-party-token"}

    first = client.post("/api/v1/auth/token", headers=headers)
    second = client.post("/api/v1/auth/token", headers=headers)
    assert first.status_code == second.status_code == 200
    assert first.json()["data"]["token"] == second.json()["data"]["token"]


def test_logout_revokes_provider_token_and_blocks_exchange(monkeypatch):
    token, _ = _create(monkeypatch)
    client = TestClient(_auth_router_app())
    client.cookies.set(settings.session_cookie_name, token)

    assert client.post("/api/v1/auth/logout").status_code == 200
    assert session_store.is_provider_token_revoked("third-party-token")

    res = client.post(
        "/api/v1/auth/token", headers={"Authorization": "Bearer third-party-token"}
    )
    assert res.status_code == 401
    assert res.json()["detail"]["error_code"] == "SKILLHUB_PROVIDER_TOKEN_REVOKED"


def test_logout_accepts_compat_provider_bearer(monkeypatch):
    token, _ = _create(monkeypatch)
    client = TestClient(_auth_router_app())
    res = client.post(
        "/api/v1/auth/logout",
        headers={"Authorization": "Bearer third-party-token"},
    )
    assert res.status_code == 200
    assert session_store.get_session(token) is None
    assert session_store.is_provider_token_revoked("third-party-token")


@pytest.mark.parametrize("expired_by", ["idle", "absolute_ttl"])
def test_logout_revokes_compat_provider_bearer_without_live_session(monkeypatch, expired_by):
    """厂商 Bearer 的会话已过期（空闲或到达绝对寿命）后登出：仍吊销厂商 token。"""
    _memory_store(monkeypatch)
    monkeypatch.setattr(core_auth, "get_oauth_user_id_and_login", _compat_identity)
    clock = [1_000_000]
    monkeypatch.setattr(session_store, "_now", lambda: clock[0])
    app = _auth_router_app()

    @app.get("/protected")
    async def protected(auth: AuthContext = Depends(require_auth)):
        return {"user_id": auth.acting_user_id}

    client = TestClient(app)
    headers = {"Authorization": "Bearer expired-vendor-token"}
    assert client.get("/protected", headers=headers).status_code == 200

    lifetime = settings.session_idle_seconds if expired_by == "idle" else settings.session_ttl_seconds
    clock[0] += int(lifetime) + 1
    assert client.post("/api/v1/auth/logout", headers=headers).status_code == 200
    assert session_store.is_provider_token_revoked("expired-vendor-token")
    assert client.get("/protected", headers=headers).status_code == 401


def test_logout_ignores_provider_bearer_never_mapped(monkeypatch):
    """本 Hub 没见过的厂商 Bearer 登出：返回成功但不写吊销记录（登出不鉴权，不能被匿名写入）。"""
    _memory_store(monkeypatch)
    client = TestClient(_auth_router_app())
    for index in range(20):
        res = client.post("/api/v1/auth/logout", headers={"Authorization": f"Bearer junk-{index}"})
        assert res.status_code == 200
    assert not session_store.is_provider_token_revoked("junk-0")
    assert not session_store.is_provider_token_revoked("junk-19")


def test_me_accepts_compat_provider_bearer_when_legacy_disabled(monkeypatch):
    _memory_store(monkeypatch)
    monkeypatch.setattr(settings, "legacy_oauth_bearer_enabled", False)

    async def _fake_identity(provider_token, provider):
        assert provider_token == "raw-provider-token"
        return ("compat-user", "compat-login")

    import plugins_market.core.auth as auth_module

    monkeypatch.setattr(auth_module, "get_oauth_user_id_and_login", _fake_identity)
    client = TestClient(_auth_router_app())
    res = client.get(
        "/api/v1/auth/me",
        headers={"Authorization": "Bearer raw-provider-token"},
    )
    assert res.status_code == 200
    assert res.json()["data"]["id"] == "compat-user"
    assert res.json()["data"]["login"] == "compat-login"


def test_reviewer_role_is_scoped_to_login_provider(monkeypatch):
    """GitHub 登录的用户与 GitCode 审核员同名时不是审核员；列入 GitHub 名单后才是。"""
    _memory_store(monkeypatch)
    monkeypatch.setattr(settings, "review_admin_usernames", "alice")
    monkeypatch.setattr(settings, "review_admin_github_usernames", "")
    gitcode_token, _ = session_store.create_session(
        user_id="gc-1", login="alice", name="Alice", provider="gitcode"
    )
    github_token, _ = session_store.create_session(
        user_id="gh-1", login="alice", name="Alice", provider="github"
    )
    app = _auth_router_app()

    @app.get("/protected")
    async def protected(auth: AuthContext = Depends(require_auth)):
        return {"admin": auth.is_market_moderation_admin}

    @app.get("/viewer")
    async def viewer(ctx=Depends(resolve_viewer_context)):
        return {"admin": ctx.is_market_moderation_admin}

    client = TestClient(app)

    def reviewer_flags(token):
        headers = {"Authorization": f"Bearer {token}"}
        me = client.get("/api/v1/auth/me", headers=headers)
        return (
            me.json()["data"]["is_market_moderation_admin"],
            client.get("/protected", headers=headers).json()["admin"],
            client.get("/viewer", headers=headers).json()["admin"],
        )

    assert reviewer_flags(gitcode_token) == (True, True, True)
    assert reviewer_flags(github_token) == (False, False, False)
    # 组群授权列表由鉴权上下文重新构造访问者上下文，同样不能把 GitHub 同名账号当成审核员。
    github_auth = AuthContext(
        is_admin=False, acting_user_id="gh-1", acting_user_name="alice", acting_user_provider="github"
    )
    assert viewer_context_for_auth(github_auth, privileged=False).is_market_moderation_admin is False

    monkeypatch.setattr(settings, "review_admin_github_usernames", "alice")
    assert reviewer_flags(github_token) == (True, True, True)


def test_logout_deletes_cookie_and_bearer_sessions_and_matches_cookie_flags(
    monkeypatch,
):
    _memory_store(monkeypatch)
    cookie_token, _ = session_store.create_session(
        user_id="u-cookie", login="cookie", name="Cookie", provider="agentos"
    )
    bearer_token, _ = session_store.create_session(
        user_id="u-bearer", login="bearer", name="Bearer", provider="agentos"
    )
    monkeypatch.setattr(settings, "session_cookie_secure", "true")
    client = TestClient(_auth_router_app())
    client.cookies.set(settings.session_cookie_name, cookie_token)

    res = client.post(
        "/api/v1/auth/logout",
        headers={"Authorization": f"Bearer {bearer_token}"},
    )
    assert res.status_code == 200
    assert session_store.get_session(cookie_token) is None
    assert session_store.get_session(bearer_token) is None

    prefix = f"{settings.session_cookie_name}=".lower()
    lines = [
        line for line in res.headers.get_list("set-cookie")
        if line.lower().startswith(prefix)
    ]
    assert lines
    for line in lines:
        lowered = line.lower()
        assert "secure" in lowered
        assert "httponly" in lowered
        assert "samesite=lax" in lowered


def test_rejected_legacy_bearer_falls_back_to_valid_cookie(monkeypatch):
    token, _ = _create(monkeypatch)
    monkeypatch.setattr(settings, "legacy_oauth_bearer_enabled", False)

    async def _reject(provider_token, provider):
        raise HTTPException(status_code=401, detail={"message": "invalid"})

    import plugins_market.core.auth as auth_module

    monkeypatch.setattr(auth_module, "get_oauth_user_id_and_login", _reject)
    client = TestClient(_auth_app())
    client.cookies.set(settings.session_cookie_name, token)

    res = client.get(
        "/protected", headers={"Authorization": "Bearer raw-provider-token"}
    )
    assert res.status_code == 200
    assert res.json()["user_id"] == "u-1"


def test_invalid_legacy_bearer_falls_back_to_valid_cookie(monkeypatch):
    token, _ = _create(monkeypatch)
    monkeypatch.setattr(settings, "legacy_oauth_bearer_enabled", True)

    import plugins_market.core.auth as auth_module

    async def _reject(token, provider):
        raise HTTPException(status_code=401, detail={"message": "invalid"})

    monkeypatch.setattr(auth_module, "get_oauth_user_id_and_login", _reject)
    client = TestClient(_auth_app())
    client.cookies.set(settings.session_cookie_name, token)

    res = client.get(
        "/protected", headers={"Authorization": "Bearer raw-provider-token"}
    )
    assert res.status_code == 200
    assert res.json()["user_id"] == "u-1"


def test_viewer_context_falls_back_to_valid_cookie_for_expired_bearer(monkeypatch):
    """可选鉴权同样受益于 R4：过期/无效第三方 Bearer + 有效 Cookie 仍返回登录用户。"""
    token, _ = _create(monkeypatch)
    monkeypatch.setattr(settings, "legacy_oauth_bearer_enabled", True)

    import plugins_market.core.auth as auth_module

    async def _expired(token, provider):
        raise HTTPException(status_code=401, detail={"message": "expired"})

    monkeypatch.setattr(auth_module, "get_oauth_user_id_and_login", _expired)

    app = FastAPI()

    @app.get("/viewer")
    async def viewer(ctx=Depends(resolve_viewer_context)):
        return {"user_id": ctx.user_id}

    client = TestClient(app)
    client.cookies.set(settings.session_cookie_name, token)
    res = client.get(
        "/viewer", headers={"Authorization": "Bearer expired-provider-token"}
    )
    assert res.status_code == 200
    assert res.json()["user_id"] == "u-1"


def test_viewer_context_accepts_compat_provider_bearer(monkeypatch):
    """可选鉴权的兼容分支：有效厂商 Bearer 识别为登录用户，吊销后回退有效 Cookie。"""
    _memory_store(monkeypatch)
    monkeypatch.setattr(core_auth, "get_oauth_user_id_and_login", _compat_identity)
    app = _auth_router_app()

    @app.get("/viewer")
    async def viewer(ctx=Depends(resolve_viewer_context)):
        return {"user_id": ctx.user_id}

    client = TestClient(app)
    headers = {"Authorization": "Bearer viewer-vendor-token"}
    assert client.get("/viewer", headers=headers).json()["user_id"] == "compat-user"

    assert client.post("/api/v1/auth/logout", headers=headers).status_code == 200
    cookie_token, _ = session_store.create_session(
        user_id="u-1", login="alice", name="Alice", provider="agentos"
    )
    client.cookies.set(settings.session_cookie_name, cookie_token)
    assert client.get("/viewer", headers=headers).json()["user_id"] == "u-1"


class _OutageStore:
    """Redis 运行中断连的故障注入：所有读写一律抛连接异常。"""

    @staticmethod
    def get(key: str):
        raise ConnectionError("redis unreachable (simulated outage)")

    @staticmethod
    def set_ex(key: str, value: str, ttl_seconds: int):
        raise ConnectionError("redis unreachable (simulated outage)")

    @staticmethod
    def delete(key: str):
        raise ConnectionError("redis unreachable (simulated outage)")

    @staticmethod
    def get_del(key: str):
        raise ConnectionError("redis unreachable (simulated outage)")


def _inject_outage(monkeypatch):
    monkeypatch.setattr(session_store, "get_oauth_str_store", lambda: _OutageStore())
    monkeypatch.setattr(oauth_routes, "get_oauth_str_store", lambda: _OutageStore())


def test_get_session_degrades_to_none_on_store_outage(monkeypatch):
    """存储读故障时按未登录返回 None，而不是把 ConnectionError 穿透成 500。"""
    token, _csrf = _create(monkeypatch)
    _inject_outage(monkeypatch)
    assert session_store.get_session(token) is None


class _WriteOutageStore:
    """读正常（走内存 store）、写故障：单独验证续期分支的容错。"""

    def __init__(self, inner):
        self._inner = inner

    def get(self, key: str):
        return self._inner.get(key)

    @staticmethod
    def set_ex(key: str, value: str, ttl_seconds: int):
        raise ConnectionError("redis unreachable (simulated write outage)")

    @staticmethod
    def delete(key: str):
        raise ConnectionError("redis unreachable (simulated write outage)")

    @staticmethod
    def get_del(self, key: str):
        raise ConnectionError("redis unreachable (simulated write outage)")


def test_get_session_renew_failure_keeps_serving(monkeypatch):
    """续期写失败不阻断请求：本次仍返回会话记录，下个请求再续。"""
    monkeypatch.setattr(settings, "session_ttl_seconds", 86400)
    monkeypatch.setattr(settings, "session_idle_seconds", 7200)
    store = _MemoryOAuthStore()
    monkeypatch.setattr(session_store, "get_oauth_str_store", lambda: store)
    token, _csrf = session_store.create_session(
        user_id="u-1", login="alice", name="Alice", provider="agentos",
    )
    monkeypatch.setattr(
        session_store, "get_oauth_str_store", lambda: _WriteOutageStore(store)
    )
    # 把 last_seen 回拨到续期节流窗口之外，强制 get_session 走 set_ex 续期分支。
    key = session_store.session_key(token)
    record = json.loads(store.get(key))
    stale_seen = record["last_seen"] - session_store.RENEW_THROTTLE_SECONDS * 2
    record["last_seen"] = stale_seen
    store.set_ex(key, json.dumps(record, ensure_ascii=False), 3600)

    record = session_store.get_session(token)
    assert record is not None
    assert record["user_id"] == "u-1"
    # 续期分支确实执行：last_seen 已在写失败前推进到当前时间。
    assert record["last_seen"] > stale_seen


def test_delete_session_reports_failure_on_store_outage(monkeypatch):
    """删除在存储故障下不抛异常但返回 False，登出路径据此显式失败。"""
    token, _csrf = _create(monkeypatch)
    _inject_outage(monkeypatch)
    assert session_store.delete_session(token) is False


def test_viewer_context_degrades_to_anonymous_on_store_outage(monkeypatch):
    """线上故障复现：带会话 Cookie 的请求在 Redis 断连时降级为匿名，而非 500。

    匿名可达的公开端点（浏览/下载）继续 200；需登录态的端点返回 401 走
    既有「跳登录页」逻辑，站点整体不雪崩。
    """
    token, _csrf = _create(monkeypatch)
    app = FastAPI()

    @app.get("/viewer")
    async def viewer(ctx=Depends(resolve_viewer_context)):
        return {"user_id": ctx.user_id}

    client = TestClient(app)
    client.cookies.set(settings.session_cookie_name, token)
    _inject_outage(monkeypatch)
    res = client.get("/viewer")
    assert res.status_code == 200
    assert res.json()["user_id"] is None


class _FlapStore:
    """半故障注入：索引 key 读正常，其余读写（会话记录等）抛连接异常。"""

    def __init__(self, inner):
        self._inner = inner

    def get(self, key: str):
        if key.startswith(session_store.PROVIDER_TOKEN_INDEX_PREFIX):
            return self._inner.get(key)
        raise ConnectionError("redis unreachable (simulated partial outage)")

    @staticmethod
    def set_ex(key: str, value: str, ttl_seconds: int):
        raise ConnectionError("redis unreachable (simulated partial outage)")

    @staticmethod
    def delete(key: str):
        raise ConnectionError("redis unreachable (simulated partial outage)")

    @staticmethod
    def get_del(key: str):
        raise ConnectionError("redis unreachable (simulated partial outage)")


def test_find_session_by_provider_token_preserves_index_on_partial_outage(monkeypatch):
    """索引可读但会话读故障时不误删幂等索引，且显式抛存储不可用。"""
    store = _MemoryOAuthStore()
    monkeypatch.setattr(session_store, "get_oauth_str_store", lambda: store)
    token, _csrf = session_store.create_session(
        user_id="u-1", login="alice", name="Alice", provider="agentos",
        provider_token="third-party-token",
    )
    # 索引正常工作：同第三方 token 幂等复用同一会话。
    assert session_store.find_session_by_provider_token("third-party-token") == token

    monkeypatch.setattr(
        session_store, "get_oauth_str_store", lambda: _FlapStore(store)
    )
    with pytest.raises(session_store.SessionStoreUnavailableError):
        session_store.find_session_by_provider_token("third-party-token")

    # 恢复后仍能经索引复用同一会话：读故障没有把索引误删成「会话不存在」。
    monkeypatch.setattr(session_store, "get_oauth_str_store", lambda: store)
    assert session_store.find_session_by_provider_token("third-party-token") == token


def test_require_auth_returns_401_on_store_outage(monkeypatch):
    """强制鉴权在存储故障下降级为 401（跳登录），而非 500 雪崩。"""
    token, _csrf = _create(monkeypatch)
    app = _auth_app()
    client = TestClient(app)
    client.cookies.set(settings.session_cookie_name, token)
    _inject_outage(monkeypatch)
    res = client.get("/protected")
    assert res.status_code == 401


def test_logout_fails_loudly_on_store_outage(monkeypatch):
    """撤销未落地时登出返回 503 且不清 Cookie，存储恢复后会话仍可重试登出。"""
    store = _MemoryOAuthStore()
    monkeypatch.setattr(session_store, "get_oauth_str_store", lambda: store)
    monkeypatch.setattr(oauth_routes, "get_oauth_str_store", lambda: store)
    token, _csrf = session_store.create_session(
        user_id="u-1", login="alice", name="Alice", provider="agentos",
        provider_token="third-party-token",
    )
    app = _auth_router_app()
    client = TestClient(app)
    client.cookies.set(settings.session_cookie_name, token)

    _inject_outage(monkeypatch)
    res = client.post("/api/v1/auth/logout")
    assert res.status_code == 503
    # 未下发清 Cookie 指令：浏览器保留会话，存储恢复后可重试登出。
    set_cookie = res.headers.get("set-cookie") or ""
    assert settings.session_cookie_name not in set_cookie

    # 存储恢复：会话记录仍在（撤销未落地就不能假装登出成功）。
    monkeypatch.setattr(session_store, "get_oauth_str_store", lambda: store)
    monkeypatch.setattr(oauth_routes, "get_oauth_str_store", lambda: store)
    assert session_store.get_session(token) is not None
    # 恢复后重试登出：撤销落地，返回 200。
    res2 = client.post("/api/v1/auth/logout")
    assert res2.status_code == 200
    assert session_store.get_session(token) is None


def test_session_exchange_returns_503_on_store_outage(monkeypatch):
    """pending 兑换期 store 故障返回带错误码的 503，而不是未处理异常 500。

    回归背景（12-21 全仓检视 P2-A）：/oauth/{provider}/session 的 get_del
    与 create_session 内 KV 写入未捕获 Redis 断连异常，登录链路裸 500。
    """
    _inject_outage(monkeypatch)
    monkeypatch.setattr(
        "plugins_market.routers.oauth_provider._assert_oauth_ready",
        lambda provider: None,
    )
    app = _auth_router_app()
    client = TestClient(app)
    res = client.post("/api/v1/auth/oauth/agentos/session", json={"session": "pending-x"})
    assert res.status_code == 503
    assert res.json()["detail"]["error_code"] == "SKILLHUB_SESSION_STORE_UNAVAILABLE"


def test_token_exchange_revocation_check_fails_closed_503_on_outage(monkeypatch):
    """/auth/token 吊销检查期 store 故障 fail-closed 503，不降级为「未吊销」。"""
    _inject_outage(monkeypatch)
    app = _auth_router_app()
    client = TestClient(app)
    res = client.post(
        "/api/v1/auth/token",
        headers={"Authorization": "Bearer third-party-token"},
    )
    assert res.status_code == 503
    assert res.json()["detail"]["error_code"] == "SKILLHUB_SESSION_STORE_UNAVAILABLE"


def test_oauth_start_state_write_failure_returns_503(monkeypatch):
    """start 阶段 state 写失败在站内报 503，不发起跳转。

    写不进 state 的跳转回来必是「状态无效」，不如直接让用户重试。
    """
    _inject_outage(monkeypatch)
    monkeypatch.setattr(
        "plugins_market.routers.oauth_provider._assert_oauth_ready",
        lambda provider: None,
    )
    app = _auth_router_app()
    client = TestClient(app)
    # agentos 是内置 provider：_provider_authorization 直接构造授权 URL，无网络。
    res = client.get("/api/v1/auth/oauth/agentos/start")
    assert res.status_code == 503
    assert res.json()["detail"]["error_code"] == "SKILLHUB_SESSION_STORE_UNAVAILABLE"


def test_oauth_store_init_retries_after_backoff(monkeypatch):
    """Redis 初始化失败后不再终 Pod 生命周期钉死内存 store：退避窗口过后重试。

    回归背景（12-21 全仓检视 P2-B）：启动窗口 Redis 抖动（重启/瞬断）曾让
    store 一次性失败后静默用进程内存，多副本下 state/pending 跨 Pod 丢失
    且不自愈。
    """
    import plugins_market.core.oauth_session_store as store_mod

    attempts = {"n": 0}

    class _Boom:
        def __init__(self, **kwargs):
            attempts["n"] += 1
            self._fired = True
            raise ConnectionError("redis down at boot")

    store_mod.reset_oauth_store_state()
    monkeypatch.setattr(store_mod.settings, "redis_host", "127.0.0.1")
    monkeypatch.setattr(store_mod, "_RedisOAuthStore", _Boom)
    monkeypatch.setattr(
        "plugins_market.core.redis_client.resolve_redis_ssl", lambda: False
    )

    first = store_mod.get_oauth_str_store()
    assert attempts["n"] == 1
    # 退化为内存兜底：往返读写走进程内（Redis 桩未被建连成功过）。
    first.set_ex("boot-outage", "v", 60)
    assert first.get("boot-outage") == "v"

    # 退避窗口内：不再重试（避免每请求打 Redis 建连风暴）。
    second = store_mod.get_oauth_str_store()
    assert attempts["n"] == 1

    # 窗口过后：重试建连（本测试中仍失败，但已证明会再次尝试）。
    store_mod.reset_oauth_store_state()
    store_mod.get_oauth_str_store()
    assert attempts["n"] == 2
