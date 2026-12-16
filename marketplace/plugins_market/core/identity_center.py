# Copyright (c) Huawei Technologies Co., Ltd. 2026. All rights reserved.

"""identity_center internal JWT verification (enabled when ``GATEWAY_IDENTITY_CENTER_URL`` is set).

The identity_center-signed RS256 JWT arrives as the caller's Bearer credential
(browser frontend / API clients send it directly; the gateway may also forward
it). This module fetches/caches the keys from ``{GATEWAY_IDENTITY_CENTER_URL}``
(``/v1/auth/jwks`` per-kid, with a single-PEM fallback at
``/v1/auth/public_key``; TTL 300s, one refetch on rotation) and verifies locally.

Migration policy:
- a JWT-shaped token that fails verification → the caller rejects with 401 (never
  falls back to the vendor path);
- a request without a token, or with a non-JWT vendor token → the legacy vendor
  OAuth login;
- ``surface != user`` (manager-plane token on the user plane) → rejected.

With the URL unset (default) the branch never runs and behavior is unchanged.
Identity mapping: ``sub → publisher_id``, ``name → publisher_name``, and ``roles``
containing ``admin``/``reviewer`` → moderation permission.
"""

from __future__ import annotations

import asyncio
import logging
import time
from typing import Any

import httpx
import jwt
from plugins_market.core.config import settings

logger = logging.getLogger(__name__)

_DEFAULT_ISSUER = "openjiuwen-identity"
_DEFAULT_AUDIENCE = "openjiuwen"
_PUBLIC_KEY_PATH = "/v1/auth/public_key"
_JWKS_PATH = "/v1/auth/jwks"
_KEY_CACHE_TTL_SECONDS = 300.0
_FETCH_TIMEOUT_SECONDS = 3.0
_LEEWAY_SECONDS = 30.0
# Forced key refreshes (signature mismatch / unknown kid) are throttled so a
# flood of bad tokens cannot turn into a key-fetch amplification against the
# identity service; a normal cache-miss fetch is never throttled.
_FORCED_REFRESH_MIN_INTERVAL_SECONDS = 30.0

_MODERATION_ROLES = frozenset({"admin", "reviewer"})


def identity_center_auth_enabled() -> bool:
    """``GATEWAY_IDENTITY_CENTER_URL`` set = try the identity_center JWT first; unset = vendor login only (current)."""
    return bool(_center_url())


def _center_url() -> str:
    return (settings.jiuwen_identity_center_url or "").strip().rstrip("/")


class IdentityCenterJwtVerifier:
    """Verify identity_center-signed RS256 JWTs locally (cached keys + one rotation refetch)."""

    def __init__(
        self,
        base_url: str,
        *,
        issuer: str = _DEFAULT_ISSUER,
        audience: str = _DEFAULT_AUDIENCE,
        fetch_timeout_seconds: float = _FETCH_TIMEOUT_SECONDS,
    ) -> None:
        self._base_url = base_url.rstrip("/")
        self._issuer = issuer
        self._audience = audience
        self._http = httpx.AsyncClient(
            timeout=max(0.5, float(fetch_timeout_seconds)),
            trust_env=False,
            follow_redirects=False,
        )
        self._public_pem: bytes | None = None
        self._key_fetched_at = 0.0
        self._jwks_cache: dict[str, Any] | None = None
        self._jwks_at = 0.0
        self._last_forced_refresh = 0.0
        self._key_lock = asyncio.Lock()

    def _allow_forced_refresh(self) -> bool:
        now = time.monotonic()
        if now - self._last_forced_refresh < _FORCED_REFRESH_MIN_INTERVAL_SECONDS:
            return False
        self._last_forced_refresh = now
        return True

    async def close(self) -> None:
        await self._http.aclose()

    async def _legacy_public_key(self) -> bytes:
        """Single-PEM fallback (compatible with older identity_center without /jwks)."""
        now = time.monotonic()
        if self._public_pem is not None and now - self._key_fetched_at < _KEY_CACHE_TTL_SECONDS:
            return self._public_pem
        async with self._key_lock:
            now = time.monotonic()
            if self._public_pem is not None and now - self._key_fetched_at < _KEY_CACHE_TTL_SECONDS:
                return self._public_pem
            response = await self._http.get(self._base_url + _PUBLIC_KEY_PATH)
            response.raise_for_status()
            pem = response.content
            # Only a parseable RSA public key may enter the cache (guard against caching an error page).
            from cryptography.hazmat.primitives import serialization
            from cryptography.hazmat.primitives.asymmetric import rsa

            key = serialization.load_pem_public_key(pem)
            if not isinstance(key, rsa.RSAPublicKey):
                raise TypeError("identity_center public key is not an RSA key")
            self._public_pem = pem
            self._key_fetched_at = time.monotonic()
            return pem

    async def _jwks(self) -> dict[str, Any]:
        now = time.monotonic()
        if self._jwks_cache is not None and now - self._jwks_at < _KEY_CACHE_TTL_SECONDS:
            return self._jwks_cache
        async with self._key_lock:
            now = time.monotonic()
            if self._jwks_cache is not None and now - self._jwks_at < _KEY_CACHE_TTL_SECONDS:
                return self._jwks_cache
            response = await self._http.get(self._base_url + _JWKS_PATH)
            response.raise_for_status()
            data = response.json()
            keys = data.get("keys") if isinstance(data, dict) else None
            if not isinstance(keys, list) or not keys or any(
                not isinstance(key, dict) or key.get("kty") != "RSA" for key in keys
            ):
                raise ValueError("identity_center JWKS is invalid")
            self._jwks_cache = data
            self._jwks_at = time.monotonic()
            return data

    async def _signing_key_pem(self, kid: str) -> bytes:
        jwks = await self._jwks()
        for key in jwks.get("keys", []):
            if key.get("kid") == kid:
                try:
                    jwk_key = jwt.PyJWK.from_dict(key, algorithm="RS256").key
                except (jwt.PyJWTError, ValueError, KeyError, TypeError):
                    continue
                from cryptography.hazmat.primitives import serialization

                return jwk_key.public_bytes(
                    serialization.Encoding.PEM,
                    serialization.PublicFormat.SubjectPublicKeyInfo,
                )
        raise jwt.InvalidKeyError(f"JWT signing key not found: {kid!r}")

    async def _verify_with_legacy_pem(self, token: str) -> dict[str, Any]:
        pem = await self._legacy_public_key()
        try:
            return _decode_token(token, pem, self._issuer, self._audience)
        except jwt.InvalidSignatureError:
            # Only a signature mismatch may be a key rotation: refetch once, but
            # at most once per window (throttled) so a flood of bad tokens cannot
            # turn into a key-fetch amplification against the identity service.
            # Claims errors (exp/iss/aud/typ/groups) and malformed tokens reject
            # directly and never touch the key cache.
            if not self._allow_forced_refresh():
                raise
            self._public_pem = None
            pem = await self._legacy_public_key()
            return _decode_token(token, pem, self._issuer, self._audience)

    async def verify(self, token: str) -> dict[str, Any]:
        """Verify the signature and iss/aud/exp/sub/typ.

        JWKS first (per-kid key selection, supports the rotation overlap window);
        single-PEM fallback when the kid is absent or the JWKS is unavailable.
        The cache is refreshed once on key rotation (throttled).
        """
        header = jwt.get_unverified_header(token)
        kid = header.get("kid") if isinstance(header, dict) else None
        if not kid:
            return await self._verify_with_legacy_pem(token)
        try:
            pem = await self._signing_key_pem(kid)
            return _decode_token(token, pem, self._issuer, self._audience)
        except jwt.InvalidKeyError:
            # Unknown kid: could be rotation. Refetch once (throttled); a
            # genuinely unknown kid stays an invalid credential.
            if not self._allow_forced_refresh():
                raise
            self._jwks_cache = None
            pem = await self._signing_key_pem(kid)
            return _decode_token(token, pem, self._issuer, self._audience)
        except (httpx.HTTPError, ValueError, KeyError, TypeError):
            return await self._verify_with_legacy_pem(token)


def _decode_token(
    token: str,
    public_pem: bytes,
    issuer: str,
    audience: str,
) -> dict[str, Any]:
    claims = jwt.decode(
        token,
        public_pem,
        algorithms=["RS256"],
        issuer=issuer,
        audience=audience,
        leeway=_LEEWAY_SECONDS,
        options={"require": ["exp", "iat", "sub"]},
    )
    if claims.get("typ", "Bearer") != "access":
        raise jwt.InvalidTokenError("JWT typ must be access")
    groups = claims.get("groups", [])
    if not isinstance(groups, list) or any(not isinstance(group, str) for group in groups):
        raise jwt.InvalidTokenError("invalid groups claim")
    return claims


_shared_verifier: IdentityCenterJwtVerifier | None = None


def _get_verifier() -> IdentityCenterJwtVerifier | None:
    """Singleton; returns None when the URL is not configured (branch disabled, falls back to vendor login)."""
    global _shared_verifier
    if _shared_verifier is None:
        base_url = _center_url()
        if not base_url:
            return None
        _shared_verifier = IdentityCenterJwtVerifier(base_url)
    return _shared_verifier


class IdentityCenterUnavailable(RuntimeError):
    """identity_center is unreachable (network error, timeout or JWKS/PEM 5xx).

    Callers must surface this as 503 (upstream outage), never as an invalid
    credential (401) — otherwise a temporary outage would log users out and
    the frontend would drop the shared SSO cookie.
    """


async def verify_identity_center_token(token: str) -> dict[str, Any] | None:
    """Verify the identity_center JWT first.

    Returns None when the URL is unset or the credential is invalid (signature,
    claims or surface). Raises :class:`IdentityCenterUnavailable` when
    identity_center itself cannot be reached — the caller decides the status.
    """
    if not identity_center_auth_enabled() or not (token or "").strip():
        return None
    verifier = _get_verifier()
    if verifier is None:
        return None
    try:
        claims = await verifier.verify(token.strip())
    except (httpx.HTTPError, TimeoutError) as exc:
        raise IdentityCenterUnavailable(str(exc)) from exc
    except Exception as exc:  # noqa: BLE001 — invalid signature/claims → invalid credential
        logger.debug("identity_center JWT verification failed: %s", type(exc).__name__)
        return None
    # skillhub is the user plane: manager-surface tokens must not reach business APIs.
    if claims.get("surface") != "user":
        return None
    return claims


def is_moderation_role(roles: Any) -> bool:
    """Whether the roles claim carries moderation permission (admin/reviewer)."""
    if not isinstance(roles, list):
        return False
    return bool({str(role).strip().lower() for role in roles} & _MODERATION_ROLES)


def looks_like_jwt(token: str) -> bool:
    """Whether the bearer string is a JWT-shaped token (three segments, JSON header with alg).

    Used to decide the migration policy: a JWT-shaped token must verify (401 on
    failure, never silently fall back to the vendor path); a non-JWT token is a
    legacy vendor token and goes to the vendor flow.
    """
    parts = (token or "").split(".")
    if len(parts) != 3 or not all(parts):
        return False
    try:
        header = jwt.get_unverified_header(token)
    except jwt.PyJWTError:
        return False
    return isinstance(header, dict) and isinstance(header.get("alg"), str)


__all__ = [
    "IdentityCenterJwtVerifier",
    "IdentityCenterUnavailable",
    "identity_center_auth_enabled",
    "is_moderation_role",
    "looks_like_jwt",
    "verify_identity_center_token",
]
