# Copyright (c) Huawei Technologies Co., Ltd. 2026. All rights reserved.

"""identity_center JWT branch: verification, require_auth/resolve_viewer_context/optional_auth, ViewerContext roles."""

from __future__ import annotations

import time
from contextlib import asynccontextmanager
from types import SimpleNamespace
from unittest.mock import AsyncMock

import httpx
import jwt
import pytest
from cryptography.hazmat.primitives import serialization
from cryptography.hazmat.primitives.asymmetric import rsa
from fastapi import HTTPException
from plugins_market.core import auth as auth_module
from plugins_market.core import identity_center as identity_center_module
from plugins_market.core.auth import (
    AuthContext,
    require_auth,
    resolve_viewer_context,
)
from plugins_market.core.config import settings
from plugins_market.core.errors import BusinessError
from plugins_market.core.identity_center import (
    IdentityCenterJwtVerifier,
    is_moderation_role,
    verify_identity_center_token,
)
from plugins_market.core.viewer_context import ViewerContext
from plugins_market.routers import oauth_provider as oauth_provider_module
from plugins_market.routers.oauth_provider import auth_me

ISSUER = "openjiuwen-identity"
AUDIENCE = "openjiuwen"
CENTER_URL = "http://identity-center:8770"


@pytest.fixture(autouse=True)
def _reset_shared_verifier():
    """Each test starts with a clean verifier singleton (no cross-test URL/JWKS cache)."""
    identity_center_module._shared_verifier = None
    yield
    identity_center_module._shared_verifier = None


def _keypair():
    key = rsa.generate_private_key(public_exponent=65537, key_size=2048)
    private_pem = key.private_bytes(
        serialization.Encoding.PEM,
        serialization.PrivateFormat.PKCS8,
        serialization.NoEncryption(),
    )
    public_pem = key.public_key().public_bytes(
        serialization.Encoding.PEM,
        serialization.PublicFormat.SubjectPublicKeyInfo,
    )
    return private_pem, public_pem


def _token(private_pem, **changes):
    now = int(time.time())
    claims = {
        "sub": "fuser_abc123",
        "name": "Alice Chen",
        "is_admin": False,
        "groups": ["federated-keycloak"],
        "roles": ["member", "publisher"],
        "tenant_id": "jiuwen-finance",
        "iss": ISSUER,
        "aud": AUDIENCE,
        "iat": now,
        "exp": now + 300,
        "jti": "jti",
        "typ": "access",
        "surface": "user",
    }
    claims.update(changes)
    return jwt.encode(claims, private_pem, algorithm="RS256")


@asynccontextmanager
async def _verifier_with_transport(handler):
    verifier = IdentityCenterJwtVerifier(CENTER_URL)
    await verifier._http.aclose()
    verifier._http = httpx.AsyncClient(transport=httpx.MockTransport(handler))
    try:
        yield verifier
    finally:
        await verifier._http.aclose()


def _key_handler(public_pem):
    def handler(request):
        assert request.url.path == "/v1/auth/public_key"
        return httpx.Response(200, content=public_pem)

    return handler


def _request():
    # ``cookies``/``method`` are read by the session-cookie auth path added upstream.
    return SimpleNamespace(
        client=SimpleNamespace(host="1.2.3.4"),
        headers={},
        cookies={},
        method="GET",
    )


class TestVerifier:

    @pytest.mark.asyncio
    async def test_valid_token(self):
        private_pem, public_pem = _keypair()
        async with _verifier_with_transport(_key_handler(public_pem)) as verifier:
            claims = await verifier.verify(_token(private_pem))
        assert claims["sub"] == "fuser_abc123"

    @pytest.mark.asyncio
    @pytest.mark.parametrize(
        "changes",
        [
            {"iss": "https://untrusted.example"},
            {"aud": "wrong"},
            {"exp": int(time.time()) - 120},
            {"typ": "ID"},
            {"groups": "admin"},
            {"groups": [1]},
        ],
    )
    async def test_invalid_claims_rejected(self, changes):
        private_pem, public_pem = _keypair()
        async with _verifier_with_transport(_key_handler(public_pem)) as verifier:
            with pytest.raises(jwt.PyJWTError):
                await verifier.verify(_token(private_pem, **changes))

    @pytest.mark.asyncio
    async def test_verify_token_returns_none_on_invalid_signature(self, monkeypatch):
        monkeypatch.setattr(settings, "jiuwen_identity_center_url", CENTER_URL)
        _, public_pem = _keypair()
        other_private, _ = _keypair()  # forged signature, identity_center reachable
        async with _verifier_with_transport(_key_handler(public_pem)) as verifier:
            identity_center_module._shared_verifier = verifier
            result = await verify_identity_center_token(_token(other_private))
        assert result is None

    @pytest.mark.asyncio
    async def test_verify_token_raises_unavailable_on_network_failure(self, monkeypatch):
        # identity_center unreachable is an upstream outage, not an invalid credential.
        monkeypatch.setattr(settings, "jiuwen_identity_center_url", CENTER_URL)
        private_pem, _ = _keypair()

        def dead_handler(request):
            raise httpx.ConnectError("identity_center down", request=request)

        async with _verifier_with_transport(dead_handler) as verifier:
            identity_center_module._shared_verifier = verifier
            with pytest.raises(identity_center_module.IdentityCenterUnavailable):
                await verify_identity_center_token(_token(private_pem))

    @pytest.mark.asyncio
    async def test_url_unset_returns_none(self, monkeypatch):
        monkeypatch.setattr(settings, "jiuwen_identity_center_url", "")
        assert await verify_identity_center_token("anything") is None


class TestRequireAuth:

    @pytest.mark.asyncio
    async def test_identity_center_jwt_branch(self, monkeypatch):
        monkeypatch.setattr(auth_module, "identity_center_auth_enabled", lambda: True)
        claims = {
            "sub": "fuser_abc123",
            "name": "Alice Chen",
            "roles": ["member", "reviewer"],
        }
        monkeypatch.setattr(
            auth_module, "verify_identity_center_token", AsyncMock(return_value=claims)
        )
        result = await require_auth(
            _request(),
            authorization="Bearer internal.jwt.token",
            x_system_token=None,
            x_oauth_provider=None,
        )
        assert isinstance(result, AuthContext)
        assert result.acting_user_id == "fuser_abc123"
        assert result.acting_user_name == "Alice Chen"
        assert result.is_market_moderation_admin is True  # reviewer role
        assert result.is_admin is False
        assert result.roles == ("member", "reviewer")

    @pytest.mark.asyncio
    async def test_jwt_admin_role_does_not_grant_site_admin(self, monkeypatch):
        """roles=[admin] grants moderation only — site system-admin stays a deployment concern."""
        monkeypatch.setattr(auth_module, "identity_center_auth_enabled", lambda: True)
        claims = {"sub": "u1", "name": "Admin", "roles": ["admin"], "is_admin": True}
        monkeypatch.setattr(
            auth_module, "verify_identity_center_token", AsyncMock(return_value=claims)
        )
        result = await require_auth(
            _request(), authorization="Bearer x", x_system_token=None, x_oauth_provider=None
        )
        assert result.is_admin is False
        assert result.is_market_moderation_admin is True

    @pytest.mark.asyncio
    async def test_fallback_to_vendor_when_jwt_invalid(self, monkeypatch):
        monkeypatch.setattr(auth_module, "identity_center_auth_enabled", lambda: True)
        monkeypatch.setattr(settings, "legacy_oauth_bearer_enabled", True)
        monkeypatch.setattr(
            auth_module, "verify_identity_center_token", AsyncMock(return_value=None)
        )
        monkeypatch.setattr(
            auth_module,
            "get_oauth_user_id_and_login",
            AsyncMock(return_value=("gitcode-1", "alice")),
        )
        result = await require_auth(
            _request(), authorization="Bearer vendor.token", x_system_token=None, x_oauth_provider=None
        )
        assert result.acting_user_id == "gitcode-1"
        assert result.acting_user_name == "alice"

    @pytest.mark.asyncio
    async def test_require_auth_503_when_identity_center_unavailable(self, monkeypatch):
        """A JWT-shaped token + unreachable identity_center must be 503, not 401."""
        monkeypatch.setattr(auth_module, "identity_center_auth_enabled", lambda: True)
        monkeypatch.setattr(settings, "jiuwen_identity_center_url", CENTER_URL)
        private_pem, _ = _keypair()

        def dead_handler(request):
            raise httpx.ConnectError("identity_center down", request=request)

        async with _verifier_with_transport(dead_handler) as verifier:
            identity_center_module._shared_verifier = verifier
            with pytest.raises(HTTPException) as exc_info:
                await require_auth(
                    _request(),
                    authorization=f"Bearer {_token(private_pem)}",
                    x_system_token=None,
                    x_oauth_provider=None,
                )
        assert exc_info.value.status_code == 503
        # Stable error code on the 503 payload (same shape as /auth/me).
        assert exc_info.value.detail["error_code"] == "SKILLHUB_IDENTITY_UNAVAILABLE"

    @pytest.mark.asyncio
    async def test_switch_off_keeps_vendor_path(self, monkeypatch):
        monkeypatch.setattr(auth_module, "identity_center_auth_enabled", lambda: False)
        monkeypatch.setattr(settings, "legacy_oauth_bearer_enabled", True)
        verify = AsyncMock()
        monkeypatch.setattr(auth_module, "verify_identity_center_token", verify)
        monkeypatch.setattr(
            auth_module,
            "get_oauth_user_id_and_login",
            AsyncMock(return_value=("gitcode-1", "alice")),
        )
        result = await require_auth(
            _request(), authorization="Bearer vendor.token", x_system_token=None, x_oauth_provider=None
        )
        assert result.acting_user_id == "gitcode-1"
        verify.assert_not_awaited()


class TestResolveViewerContext:

    @pytest.mark.asyncio
    async def test_jwt_branch_carries_roles(self, monkeypatch):
        monkeypatch.setattr(auth_module, "identity_center_auth_enabled", lambda: True)
        claims = {"sub": "u1", "name": "Bob", "roles": ["member", "reviewer"]}
        monkeypatch.setattr(
            auth_module, "verify_identity_center_token", AsyncMock(return_value=claims)
        )
        viewer = await resolve_viewer_context(
            _request(), authorization="Bearer x", x_system_token=None, x_oauth_provider=None
        )
        assert viewer.user_id == "u1"
        assert viewer.roles == ("member", "reviewer")
        assert viewer.is_market_moderation_admin is True

    @pytest.mark.asyncio
    async def test_fallback_to_vendor(self, monkeypatch):
        monkeypatch.setattr(auth_module, "identity_center_auth_enabled", lambda: True)
        monkeypatch.setattr(settings, "legacy_oauth_bearer_enabled", True)
        monkeypatch.setattr(
            auth_module, "verify_identity_center_token", AsyncMock(return_value=None)
        )
        monkeypatch.setattr(
            auth_module,
            "get_oauth_user_id_and_login",
            AsyncMock(return_value=("gitcode-9", "carol")),
        )
        viewer = await resolve_viewer_context(
            _request(), authorization="Bearer vendor.token", x_system_token=None, x_oauth_provider=None
        )
        assert viewer.user_id == "gitcode-9"
        assert viewer.roles is None


class TestViewerContextRoles:

    def test_moderation_admin_from_roles(self):
        viewer = ViewerContext(
            user_id="u1", user_login="carol", is_system_admin=False,
            roles=("member", "reviewer"),
        )
        assert viewer.is_market_moderation_admin is True

    def test_jwt_identity_without_roles_does_not_fall_back_to_username(self, monkeypatch):
        """A JWT identity with empty roles is not a moderator, even if the display
        name matches the configured reviewer list (roles-only verdict)."""
        monkeypatch.setattr(
            "plugins_market.core.viewer_context.is_market_moderation_username",
            lambda login: login == "carol",
        )
        viewer = ViewerContext(
            user_id="u1", user_login="carol", is_system_admin=False, roles=()
        )
        assert viewer.is_market_moderation_admin is False

    def test_no_roles_falls_back_to_username_list(self, monkeypatch):
        monkeypatch.setattr(
            "plugins_market.core.viewer_context.is_market_moderation_username",
            lambda login: login == "carol",
        )
        viewer = ViewerContext(user_id="u1", user_login="carol", is_system_admin=False)
        assert viewer.is_market_moderation_admin is True
        viewer2 = ViewerContext(user_id="u1", user_login="bob", is_system_admin=False)
        assert viewer2.is_market_moderation_admin is False


class TestRoleHelpers:

    def test_is_moderation_role(self):
        assert is_moderation_role(["member", "admin"]) is True
        assert is_moderation_role(["member", "reviewer"]) is True
        assert is_moderation_role(["member", "publisher"]) is False
        assert is_moderation_role(None) is False


def _b64url_int(value: int) -> str:
    import base64

    raw = value.to_bytes(max(1, (value.bit_length() + 7) // 8), "big")
    return base64.urlsafe_b64encode(raw).rstrip(b"=").decode("ascii")


def _jwk(public_pem, kid):
    from cryptography.hazmat.primitives import serialization

    numbers = serialization.load_pem_public_key(public_pem).public_numbers()
    return {"kty": "RSA", "kid": kid, "use": "sig", "alg": "RS256",
            "n": _b64url_int(numbers.n), "e": _b64url_int(numbers.e)}


def _token_with_kid(private_pem, kid, **changes):
    now = int(time.time())
    claims = {"sub": "fuser_abc123", "name": "Alice Chen", "roles": ["member"],
              "tenant_id": "jiuwen-finance", "iss": ISSUER, "aud": AUDIENCE,
              "iat": now, "exp": now + 300, "jti": "jti", "typ": "access", "surface": "user"}
    claims.update(changes)
    return jwt.encode(claims, private_pem, algorithm="RS256", headers={"kid": kid})


class TestJwks:

    @pytest.mark.asyncio
    async def test_verifies_by_kid(self):
        priv1, pub1 = _keypair()
        priv2, pub2 = _keypair()

        def handler(request):
            assert request.url.path == "/v1/auth/jwks"
            return httpx.Response(200, json={"keys": [_jwk(pub1, "k1"), _jwk(pub2, "k2")]})

        async with _verifier_with_transport(handler) as verifier:
            assert (await verifier.verify(_token_with_kid(priv1, "k1")))["sub"] == "fuser_abc123"
            assert (await verifier.verify(_token_with_kid(priv2, "k2")))["sub"] == "fuser_abc123"

    @pytest.mark.asyncio
    async def test_jwks_unavailable_falls_back_to_pem(self):
        priv1, pub1 = _keypair()

        def handler(request):
            if request.url.path == "/v1/auth/jwks":
                return httpx.Response(404)
            assert request.url.path == "/v1/auth/public_key"
            return httpx.Response(200, content=pub1)

        async with _verifier_with_transport(handler) as verifier:
            assert (await verifier.verify(_token(priv1)))["sub"] == "fuser_abc123"


class TestAuthMe:

    @pytest.mark.asyncio
    async def test_auth_me_returns_identity_claims(self, monkeypatch):
        """/auth/me with a valid identity_center JWT returns the same shape as the vendor endpoint."""
        monkeypatch.setattr(oauth_provider_module, "identity_center_auth_enabled", lambda: True)
        monkeypatch.setattr(settings, "jiuwen_identity_center_url", CENTER_URL)
        private_pem, public_pem = _keypair()
        async with _verifier_with_transport(_key_handler(public_pem)) as verifier:
            identity_center_module._shared_verifier = verifier
            result = await auth_me(
                _request(),
                authorization=f"Bearer {_token(private_pem)}",
                x_oauth_provider=None,
            )
        assert result.code == 200
        assert result.data["id"] == "fuser_abc123"
        assert result.data["login"] == "fuser_abc123"
        assert result.data["is_market_moderation_admin"] is False  # roles=[member, publisher]
        assert result.data["csrf_cookie_name"] == settings.session_csrf_cookie_name

    @pytest.mark.asyncio
    async def test_auth_me_rejects_invalid_jwt(self, monkeypatch):
        """A JWT-shaped token that fails verification is 401 with a stable error code (no vendor fallback)."""
        monkeypatch.setattr(oauth_provider_module, "identity_center_auth_enabled", lambda: True)
        monkeypatch.setattr(settings, "jiuwen_identity_center_url", CENTER_URL)
        _, public_pem = _keypair()
        other_private, _ = _keypair()  # forged signature, identity_center reachable
        async with _verifier_with_transport(_key_handler(public_pem)) as verifier:
            identity_center_module._shared_verifier = verifier
            with pytest.raises(BusinessError) as exc_info:
                await auth_me(
                    _request(),
                    authorization=f"Bearer {_token(other_private)}",
                    x_oauth_provider=None,
                )
        assert exc_info.value.status_code == 401
        assert exc_info.value.error_code == "SKILLHUB_AUTH_TOKEN_INVALID"

    @pytest.mark.asyncio
    async def test_auth_me_503_when_identity_center_unavailable(self, monkeypatch):
        """Upstream outage is 503 (stable error code), never a logged-out 401."""
        monkeypatch.setattr(oauth_provider_module, "identity_center_auth_enabled", lambda: True)
        monkeypatch.setattr(settings, "jiuwen_identity_center_url", CENTER_URL)
        private_pem, _ = _keypair()

        def dead_handler(request):
            raise httpx.ConnectError("identity_center down", request=request)

        async with _verifier_with_transport(dead_handler) as verifier:
            identity_center_module._shared_verifier = verifier
            with pytest.raises(BusinessError) as exc_info:
                await auth_me(
                    _request(),
                    authorization=f"Bearer {_token(private_pem)}",
                    x_oauth_provider=None,
                )
        assert exc_info.value.status_code == 503
        assert exc_info.value.error_code == "SKILLHUB_IDENTITY_UNAVAILABLE"


class TestKeyRefreshPolicy:

    @pytest.mark.asyncio
    async def test_claims_error_does_not_refresh_keys(self):
        """An expired token is a credential error, not rotation: the key cache is not touched."""
        private_pem, public_pem = _keypair()
        calls = {"n": 0}

        def handler(request):
            calls["n"] += 1
            assert request.url.path == "/v1/auth/public_key"
            return httpx.Response(200, content=public_pem)

        async with _verifier_with_transport(handler) as verifier:
            with pytest.raises(jwt.ExpiredSignatureError):
                await verifier.verify(_token(private_pem, exp=int(time.time()) - 120))
            # One initial fetch; the claims rejection must not clear/refetch the PEM.
            assert calls["n"] == 1

    @pytest.mark.asyncio
    async def test_forced_pem_refresh_is_throttled(self):
        """A flood of bad-signature kid-less tokens may force at most one refetch per window."""
        _, public_pem = _keypair()
        forged_private, _ = _keypair()
        calls = {"n": 0}

        def handler(request):
            calls["n"] += 1
            assert request.url.path == "/v1/auth/public_key"
            return httpx.Response(200, content=public_pem)

        async with _verifier_with_transport(handler) as verifier:
            for _ in range(3):
                with pytest.raises(jwt.InvalidSignatureError):
                    await verifier.verify(_token(forged_private))
            # Initial fetch + exactly one forced refresh; the following two tokens
            # are rejected without touching the identity service again.
            assert calls["n"] == 2
