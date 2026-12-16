# Copyright (c) Huawei Technologies Co., Ltd. 2026. All rights reserved.

"""鉴权：Authorization Bearer 与 X-System-Token 二选一，不能同时传也不能都不传。"""

from __future__ import annotations

import secrets
from dataclasses import dataclass
from typing import Optional

from fastapi import Header, HTTPException, Request, status

from common.security.security_utils import SecurityUtils
from plugins_market.core.config import settings
from plugins_market.core.errors import auth_error_payload, http_error_payload
from plugins_market.core.logging import get_logger
from plugins_market.core.context import set_user_id, set_user_name
from plugins_market.core.identity_center import (
    IdentityCenterUnavailable,
    identity_center_auth_enabled,
    is_moderation_role,
    looks_like_jwt,
    verify_identity_center_token,
)
from plugins_market.core.oauth_user_profile import fetch_oauth_user_profile
from plugins_market.core.review_admins import is_market_moderation_username
from plugins_market.core.session_store import (
    get_session,
    is_session_token,
)
from plugins_market.core.viewer_context import ViewerContext

logger = get_logger(__name__)


def _http_exception(
    status_code: int,
    message: str,
    *,
    error: str | None = None,
    auth_error_code: str | None = None,
) -> HTTPException:
    payload = (
        auth_error_payload(
            status_code=status_code,
            message=message,
            error=error or "auth_error",
            error_code=auth_error_code,
        )
        if status_code in (status.HTTP_401_UNAUTHORIZED, status.HTTP_403_FORBIDDEN)
        else http_error_payload(
            status_code=status_code,
            message=message,
            error=error,
            error_code=auth_error_code,
        )
    )
    return HTTPException(status_code=status_code, detail=payload)


def _is_market_moderation_admin(*, is_system_admin: bool, acting_user_name: Optional[str]) -> bool:
    if is_system_admin:
        return True
    return is_market_moderation_username(acting_user_name)


@dataclass(frozen=True, slots=True)
class AuthContext:
    is_admin: bool
    acting_user_id: str
    acting_user_name: Optional[str] = None
    is_market_moderation_admin: bool = False
    roles: tuple[str, ...] = ()
    ip_address: Optional[str] = None
    user_agent: Optional[str] = None


@dataclass(frozen=True, slots=True)
class OAuthIdentity:
    """一次 OAuth 会话/令牌解析出的身份。

    ``provider_token`` 是第三方 OAuth access_token（会话模式下来自服务端加密存储），
    仅少数需要代用户调用厂商 API 的端点（GitHub 标星、发布身份解析）使用。
    """

    user_id: str
    login: str
    provider: str
    provider_token: Optional[str] = None
    is_session: bool = False
    name: Optional[str] = None
    avatar_url: Optional[str] = None


SESSION_CSRF_HEADER = "X-CSRF-Token"
_UNSAFE_METHODS = frozenset({"POST", "PUT", "PATCH", "DELETE"})


def session_cookie_token(request: Optional[Request]) -> Optional[str]:
    if request is None:
        return None
    raw = request.cookies.get(settings.session_cookie_name) or ""
    token = raw.strip()
    return token or None


def validate_session_csrf(request: Optional[Request], record: dict) -> None:
    """Cookie 会话的写请求必须携带与会话记录一致的 X-CSRF-Token（双提交）。"""
    if request is None or request.method.upper() not in _UNSAFE_METHODS:
        return
    expected = str(record.get("csrf") or "")
    supplied = (request.headers.get(SESSION_CSRF_HEADER) or "").strip()
    # compare_digest 的 str 重载仅支持 ASCII；头值可能含非 ASCII 字符
    # （HTTP 头实际按 latin-1 解码），先编码为 bytes，避免 TypeError 变成 500。
    if (
        not expected
        or not supplied
        or not secrets.compare_digest(expected.encode("utf-8"), supplied.encode("utf-8"))
    ):
        raise _http_exception(
            status.HTTP_403_FORBIDDEN,
            "Invalid or missing CSRF token",
            error="csrf_token_invalid",
            auth_error_code="SKILLHUB_CSRF_TOKEN_INVALID",
        )


def _identity_from_session_record(record: dict) -> OAuthIdentity:
    user_id = str(record.get("user_id") or "").strip()
    if not user_id:
        raise _http_exception(
            status.HTTP_401_UNAUTHORIZED,
            "Invalid session",
            error="auth_session_invalid",
            auth_error_code="SKILLHUB_AUTH_SESSION_INVALID",
        )
    login = str(record.get("login") or "").strip() or user_id
    return OAuthIdentity(
        user_id=user_id,
        login=login,
        provider=str(record.get("provider") or "").strip(),
        provider_token=record.get("provider_token"),
        is_session=True,
        name=str(record.get("name") or "").strip() or login,
        avatar_url=record.get("avatar_url"),
    )


async def resolve_oauth_identity(
    request: Optional[Request],
    authorization: Optional[str] = None,
    x_oauth_provider: Optional[str] = None,
    *,
    enforce_csrf: bool = True,
) -> OAuthIdentity:
    """解析调用者身份，优先级：显式 Bearer > 会话 Cookie。

    - ``Authorization: Bearer skhub_sess_...``：供 CLI/API 使用，不校验 CSRF。
    - legacy 第三方 Bearer：仅在 ``MARKET_LEGACY_OAUTH_BEARER_ENABLED=true`` 时放行，
      保持旧行为（实时调用厂商 userinfo）。
    - 会话 Cookie：浏览器使用，必须存在且未过期；写请求校验 CSRF。

    显式会话 Bearer 优先；legacy 第三方 Bearer 被拒（开关关闭或 token 无效）时，
    若请求同时带有会话 Cookie，则回退到 Cookie 分支，避免旧客户端带着无效 Bearer
    把合法浏览器会话一起拖成 401。无 Cookie 才返回 Bearer 的 401。
    """
    bearer = extract_bearer_token(authorization)
    cookie_token = session_cookie_token(request)
    if bearer:
        if is_session_token(bearer):
            record = get_session(bearer)
            if not record:
                raise _http_exception(
                    status.HTTP_401_UNAUTHORIZED,
                    "Session expired or invalid",
                    error="auth_session_invalid",
                    auth_error_code="SKILLHUB_AUTH_SESSION_INVALID",
                )
            return _identity_from_session_record(record)

        # legacy 第三方 Bearer：被拒时记录错误，供无 Cookie 场景抛出。
        legacy_error: HTTPException | None = None
        if not settings.legacy_oauth_bearer_enabled:
            legacy_error = _http_exception(
                status.HTTP_401_UNAUTHORIZED,
                "Invalid or expired access token",
                error="auth_token_invalid",
                auth_error_code="SKILLHUB_AUTH_TOKEN_INVALID",
            )
        else:
            try:
                prov = normalize_oauth_provider_header(x_oauth_provider)
                uid, login = await get_oauth_user_id_and_login(bearer, prov)
                return OAuthIdentity(
                    user_id=uid,
                    login=login,
                    provider=prov,
                    provider_token=bearer,
                    name=login,
                )
            except HTTPException as exc:
                legacy_error = exc
        if not cookie_token:
            if legacy_error is not None:
                raise legacy_error
            # 显式兜底（不使用 assert，避免 -O 下被移除 / G.TES.01）。
            raise _http_exception(
                status.HTTP_401_UNAUTHORIZED,
                "Invalid or expired access token",
                error="auth_token_invalid",
                auth_error_code="SKILLHUB_AUTH_TOKEN_INVALID",
            )

    # 会话 Cookie 分支（显式会话 Bearer 已在上方返回；legacy Bearer 无效时也回退到这里）。
    if cookie_token:
        record = get_session(cookie_token)
        if not record:
            raise _http_exception(
                status.HTTP_401_UNAUTHORIZED,
                "Session expired or invalid",
                error="auth_session_invalid",
                auth_error_code="SKILLHUB_AUTH_SESSION_INVALID",
            )
        if enforce_csrf:
            validate_session_csrf(request, record)
        return _identity_from_session_record(record)

    raise _http_exception(
        status.HTTP_401_UNAUTHORIZED,
        "Missing authorization: provide a skillhub session cookie, "
        "Authorization: Bearer <token>, or X-System-Token",
        error="auth_header_missing",
        auth_error_code="SKILLHUB_AUTH_HEADER_MISSING",
    )


def _has_bearer(authorization: Optional[str]) -> bool:
    return bool(
        authorization
        and authorization.strip().lower().startswith("bearer ")
        and authorization[7:].strip()
    )


def _has_system_token(x_system_token: Optional[str]) -> bool:
    return bool(x_system_token is not None and x_system_token.strip())


def _resolved_system_admin_token() -> str:
    return SecurityUtils.get_decrypt_secret("SYSTEM_ADMIN_TOKEN", default="") or ""


def extract_bearer_token(authorization: Optional[str]) -> Optional[str]:
    if not _has_bearer(authorization):
        return None
    return authorization[7:].strip()


def _identity_claims_to_identity(claims: dict) -> tuple[str, str, tuple[str, ...]]:
    """identity_center JWT claims → (user_id, user_name, roles)。"""
    user_id = str(claims.get("sub") or "").strip()
    name = str(claims.get("name") or user_id).strip() or user_id
    roles = tuple(
        str(role).strip() for role in (claims.get("roles") or []) if str(role).strip()
    )
    return user_id, name, roles


def normalize_oauth_provider_header(raw: Optional[str]) -> str:
    """请求头 X-OAuth-Provider：缺省 gitcode；非法值抛 400。"""
    if raw is None or not str(raw).strip():
        return "gitcode"
    p = str(raw).strip().lower()
    if p in ("gitcode", "github", "agentos"):
        return p
    from plugins_market.identity_extensions.registry import get_runtime_registry
    if get_runtime_registry().get(p) is not None:
        return p
    raise _http_exception(
        status.HTTP_400_BAD_REQUEST,
        "Invalid X-OAuth-Provider; allowed: gitcode, github, agentos",
        error="invalid_oauth_provider",
    )


async def get_oauth_user_id_and_login(token: str, provider: str) -> tuple[str, str]:
    """返回 (OAuth 厂商用户 id, 展示用发布者名)。token 无效则抛 401。"""
    profile = await fetch_oauth_user_profile(provider, token)
    if not profile:
        raise _http_exception(
            status.HTTP_401_UNAUTHORIZED,
            "Invalid or expired access token",
            error="auth_token_invalid",
            auth_error_code="SKILLHUB_AUTH_TOKEN_INVALID",
        )
    gid = str(profile["id"]).strip()
    if not gid:
        raise _http_exception(
            status.HTTP_401_UNAUTHORIZED,
            "Invalid or expired access token",
            error="auth_token_invalid",
            auth_error_code="SKILLHUB_AUTH_TOKEN_INVALID",
        )
    login = (profile.get("login") or profile.get("username") or "").strip() or gid
    return gid, login


async def get_oauth_user_id(token: str, provider: str) -> str:
    """返回 OAuth 厂商用户 id（字符串）。token 无效则抛 401。"""
    uid, _ = await get_oauth_user_id_and_login(token, provider)
    return uid


async def require_auth(
    request: Request,
    authorization: Optional[str] = Header(None),
    x_system_token: Optional[str] = Header(None, alias="X-System-Token"),
    x_oauth_provider: Optional[str] = Header(None, alias="X-OAuth-Provider"),
) -> AuthContext:
    """
    接口鉴权，三选一：
    - 服务端会话 Cookie（浏览器；写请求需带 X-CSRF-Token）；
    - ``Authorization: Bearer skhub_sess_...``（CLI/API）；
    - ``X-System-Token``（系统管理员）。

    legacy 第三方 Bearer 仅在 ``MARKET_LEGACY_OAUTH_BEARER_ENABLED=true`` 时接受；
    会话请求不再需要 ``X-OAuth-Provider``。
    """
    has_bearer = _has_bearer(authorization)
    has_system = _has_system_token(x_system_token)
    has_session_cookie = bool(session_cookie_token(request))

    if has_bearer and has_system:
        raise _http_exception(
            status.HTTP_401_UNAUTHORIZED,
            "Cannot use both Authorization and X-System-Token; provide exactly one",
            error="auth_headers_conflict",
            auth_error_code="SKILLHUB_AUTH_HEADERS_CONFLICT",
        )
    if not has_bearer and not has_system and not has_session_cookie:
        raise _http_exception(
            status.HTTP_401_UNAUTHORIZED,
            "Missing authorization: provide a skillhub session cookie, "
            "Authorization: Bearer <token>, or X-System-Token (exactly one)",
            error="auth_header_missing",
            auth_error_code="SKILLHUB_AUTH_HEADER_MISSING",
        )

    client_ip = request.client.host if request.client else None
    ua = request.headers.get("user-agent")

    if has_system:
        system_admin_token = _resolved_system_admin_token()
        if system_admin_token and x_system_token.strip() == system_admin_token:
            set_user_id(settings.system_admin_user)
            set_user_name(settings.system_admin_user)
            return AuthContext(
                is_admin=True,
                acting_user_id=settings.system_admin_user,
                acting_user_name=settings.system_admin_user,
                is_market_moderation_admin=True,
                ip_address=client_ip,
                user_agent=ua,
            )
        raise _http_exception(
            status.HTTP_401_UNAUTHORIZED,
            "Invalid X-System-Token",
            error="system_token_invalid",
            auth_error_code="SKILLHUB_SYSTEM_TOKEN_INVALID",
        )

    # identity_center JWT 分支（配置 GATEWAY_IDENTITY_CENTER_URL 时）：先本地验签内部 JWT，
    # sub→publisher_id、name→publisher_name、roles→审核权限；JWT 形 token 验签失败 401 不回落。
    if identity_center_auth_enabled():
        token = extract_bearer_token(authorization) or ""
        try:
            claims = await verify_identity_center_token(token)
        except IdentityCenterUnavailable:
            # Upstream outage is 503, never 401: a temporary identity_center
            # unavailability must not be treated as a logged-out client (the
            # frontend keeps the SSO cookie on 503 and retries later).
            raise _http_exception(
                status.HTTP_503_SERVICE_UNAVAILABLE,
                "Authentication service unavailable",
                error="auth_service_unavailable",
                auth_error_code="SKILLHUB_IDENTITY_UNAVAILABLE",
            )
        if claims is not None:
            user_id, user_name, roles = _identity_claims_to_identity(claims)
            set_user_id(user_id)
            set_user_name(user_name)
            return AuthContext(
                # A JWT never grants the site system-admin capability; that stays a
                # deployment concern (X-System-Token). Moderation is roles-only.
                is_admin=False,
                acting_user_id=user_id,
                acting_user_name=user_name,
                is_market_moderation_admin=is_moderation_role(claims.get("roles")),
                roles=roles,
                ip_address=client_ip,
                user_agent=ua,
            )
        if looks_like_jwt(token):
            # A JWT-shaped token that fails verification must not fall back to the vendor path.
            raise _http_exception(
                status.HTTP_401_UNAUTHORIZED,
                "Invalid or expired identity token",
                error="auth_token_invalid",
                auth_error_code="SKILLHUB_AUTH_TOKEN_INVALID",
            )
    identity = await resolve_oauth_identity(request, authorization, x_oauth_provider)
    set_user_id(identity.user_id)
    set_user_name(identity.login)
    return AuthContext(
        is_admin=False,
        acting_user_id=identity.user_id,
        acting_user_name=identity.login,
        is_market_moderation_admin=_is_market_moderation_admin(
            is_system_admin=False,
            acting_user_name=identity.login,
        ),
        ip_address=client_ip,
        user_agent=ua,
    )


async def resolve_viewer_context(
    request: Request,
    authorization: Optional[str] = Header(None),
    x_system_token: Optional[str] = Header(None, alias="X-System-Token"),
    x_oauth_provider: Optional[str] = Header(None, alias="X-OAuth-Provider"),
) -> ViewerContext:
    """可选鉴权：无凭证/无效凭证视为匿名；会话 Cookie 的写请求仍校验 CSRF。"""
    anonymous = ViewerContext(user_id=None, user_login=None, is_system_admin=False)
    has_bearer = _has_bearer(authorization)
    has_system = _has_system_token(x_system_token)
    if has_bearer and has_system:
        return anonymous
    if has_system:
        system_admin_token = _resolved_system_admin_token()
        if system_admin_token and x_system_token.strip() == system_admin_token:
            u = settings.system_admin_user
            set_user_id(u)
            set_user_name(u)
            return ViewerContext(user_id=u, user_login=u, is_system_admin=True)
        return anonymous

    if has_bearer:
        token = extract_bearer_token(authorization) or ""
        if not token:
            return anonymous
        # identity_center JWT 分支：先验签，成功即用 claims；JWT 形失败匿名，不回落厂商。
        if identity_center_auth_enabled():
            try:
                claims = await verify_identity_center_token(token)
            except IdentityCenterUnavailable:
                # Only a JWT-shaped token can reach the verifier; surface the
                # outage as 503 instead of an anonymous (→ 401) result.
                if looks_like_jwt(token):
                    raise _http_exception(
                        status.HTTP_503_SERVICE_UNAVAILABLE,
                        "Authentication service unavailable",
                        error="auth_service_unavailable",
                        auth_error_code="SKILLHUB_IDENTITY_UNAVAILABLE",
                    )
                return anonymous
            if claims is not None:
                uid, login, roles = _identity_claims_to_identity(claims)
                set_user_id(uid)
                set_user_name(login)
                return ViewerContext(
                    user_id=uid,
                    user_login=login,
                    is_system_admin=False,
                    roles=roles,
                )
            if looks_like_jwt(token):
                # A JWT-shaped token that fails verification is treated as anonymous (no vendor fallback).
                return anonymous
        if is_session_token(token):
            record = get_session(token)
            if not record:
                return anonymous
            uid = str(record.get("user_id") or "").strip()
            if uid:
                login = str(record.get("login") or "").strip() or uid
                set_user_id(uid)
                set_user_name(login)
                return ViewerContext(user_id=uid, user_login=login, is_system_admin=False)
            return anonymous
        if settings.legacy_oauth_bearer_enabled:
            try:
                prov = normalize_oauth_provider_header(x_oauth_provider)
                uid, login = await get_oauth_user_id_and_login(token, prov)
                set_user_id(uid)
                set_user_name(login)
                return ViewerContext(user_id=uid, user_login=login, is_system_admin=False)
            except HTTPException:
                # legacy Bearer 被拒（开关关闭/无效）：回退 Cookie 分支（R4）。
                pass

    cookie_token = session_cookie_token(request)
    if cookie_token:
        record = get_session(cookie_token)
        if record:
            validate_session_csrf(request, record)
            uid = str(record.get("user_id") or "").strip()
            if uid:
                login = str(record.get("login") or "").strip() or uid
                set_user_id(uid)
                set_user_name(login)
                return ViewerContext(user_id=uid, user_login=login, is_system_admin=False)
    return anonymous


async def optional_auth(
    request: Request,
    authorization: Optional[str] = Header(None),
    x_system_token: Optional[str] = Header(None, alias="X-System-Token"),
    x_oauth_provider: Optional[str] = Header(None, alias="X-OAuth-Provider"),
) -> None:
    if _has_system_token(x_system_token):
        system_admin_token = _resolved_system_admin_token()
        if system_admin_token and x_system_token.strip() == system_admin_token:
            set_user_id(settings.system_admin_user)
            set_user_name(settings.system_admin_user)
        return

    if _has_bearer(authorization):
        token = extract_bearer_token(authorization) or ""
        if not token:
            return
        # identity_center JWT 分支：先验签，成功即用 claims；JWT 形失败匿名，不回落厂商。
        if identity_center_auth_enabled():
            try:
                claims = await verify_identity_center_token(token)
            except IdentityCenterUnavailable:
                if looks_like_jwt(token):
                    raise _http_exception(
                        status.HTTP_503_SERVICE_UNAVAILABLE,
                        "Authentication service unavailable",
                        error="auth_service_unavailable",
                        auth_error_code="SKILLHUB_IDENTITY_UNAVAILABLE",
                    )
                return
            if claims is not None:
                uid, login, _ = _identity_claims_to_identity(claims)
                set_user_id(uid)
                set_user_name(login)
                return
            if looks_like_jwt(token):
                # A JWT-shaped token that fails verification is treated as anonymous (no vendor fallback).
                return
        if is_session_token(token):
            record = get_session(token)
            if record:
                uid = str(record.get("user_id") or "").strip()
                if uid:
                    set_user_id(uid)
            return
        if settings.legacy_oauth_bearer_enabled:
            try:
                prov = normalize_oauth_provider_header(x_oauth_provider)
                oauth_user_id = await get_oauth_user_id(token, prov)
                set_user_id(oauth_user_id)
                return
            except HTTPException:
                # legacy Bearer 被拒（开关关闭/无效）：回退 Cookie 分支（R4）。
                pass

    cookie_token = session_cookie_token(request)
    if cookie_token:
        record = get_session(cookie_token)
        if record:
            validate_session_csrf(request, record)
            uid = str(record.get("user_id") or "").strip()
            if uid:
                set_user_id(uid)
        return
