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
from plugins_market.core.oauth_user_profile import fetch_oauth_user_profile
from plugins_market.core.rate_limit import allow_provider_token_verify, client_ip_from_scope
from plugins_market.core.review_admins import is_market_moderation_admin_login
from plugins_market.core.session_crypto import SessionCryptoError
from plugins_market.core.session_store import (
    create_session,
    find_session_by_provider_token,
    get_session,
    is_provider_token_revoked,
    is_provider_token_verify_failed,
    is_session_token,
    mark_provider_token_verify_failed,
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
        )
    )
    return HTTPException(status_code=status_code, detail=payload)


def _is_market_moderation_admin(
    *, is_system_admin: bool, acting_user_name: Optional[str], acting_user_provider: Optional[str]
) -> bool:
    if is_system_admin:
        return True
    return is_market_moderation_admin_login(acting_user_provider, acting_user_name)


@dataclass(frozen=True, slots=True)
class AuthContext:
    is_admin: bool
    acting_user_id: str
    acting_user_name: Optional[str] = None
    is_market_moderation_admin: bool = False
    ip_address: Optional[str] = None
    user_agent: Optional[str] = None
    acting_user_provider: Optional[str] = None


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
    - 旧客户端第三方 Bearer：开关关闭时映射为服务端会话；开关打开时保持旧
      的实时厂商 userinfo 行为。
    - 会话 Cookie：浏览器使用，必须存在且未过期；写请求校验 CSRF。

    显式会话 Bearer 优先；第三方 Bearer 被拒（token 无效，或外呼校验预算超限）时，
    若请求同时带有会话 Cookie，则回退到 Cookie 分支，避免旧客户端带着无效 Bearer
    把合法浏览器会话一起拖成 401。无 Cookie 才返回 Bearer 自己的错误。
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

        # 第三方 Bearer：被拒时记录错误，供无 Cookie 场景抛出。
        legacy_error: HTTPException | None = None
        try:
            if settings.legacy_oauth_bearer_enabled:
                prov = normalize_oauth_provider_header(x_oauth_provider)
                uid, login = await get_oauth_user_id_and_login(bearer, prov)
                return OAuthIdentity(
                    user_id=uid,
                    login=login,
                    provider=prov,
                    provider_token=bearer,
                    name=login,
                )
            return await resolve_provider_bearer_identity(
                bearer, x_oauth_provider, client_key=_provider_verify_client_key(request)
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
        # 无效 token（401）与外呼校验预算超限（429）都按「Bearer 不可用」回退 Cookie；
        # 其余错误（非法 X-OAuth-Provider、存储故障）如实抛出，不伪装成会话失效。
        if (
            legacy_error is not None
            and legacy_error.status_code
            not in (status.HTTP_401_UNAUTHORIZED, status.HTTP_429_TOO_MANY_REQUESTS)
        ):
            raise legacy_error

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


def _provider_verify_client_key(request: Optional[Request]) -> str:
    """厂商 token 外呼预算的来源维度：客户端 IP（与限流中间件同一取法）。"""
    if request is None:
        return "unknown"
    return client_ip_from_scope(
        request.scope, trust_forwarded=settings.rate_limit_trust_forwarded
    )


def _ensure_provider_token_verifiable(token: str, provider: str, client_key: str) -> None:
    """外呼厂商 userinfo 前的护栏：命中负缓存或来源预算耗尽时直接拒绝，不再外呼。"""
    if is_provider_token_verify_failed(token, provider):
        raise _http_exception(
            status.HTTP_401_UNAUTHORIZED,
            "Invalid or expired access token",
            error="auth_token_invalid",
            auth_error_code="SKILLHUB_AUTH_TOKEN_INVALID",
        )
    limit = int(settings.session_provider_token_verify_per_minute)
    if not allow_provider_token_verify(client_key, limit_per_minute=limit):
        logger.info(
            "provider token verify budget exhausted client=%s limit=%s", client_key[:64], limit
        )
        raise _http_exception(
            status.HTTP_429_TOO_MANY_REQUESTS,
            "请求过于频繁，请稍后再试",
            error="rate_limited",
        )


async def resolve_provider_bearer_identity(
    token: str,
    x_oauth_provider: Optional[str],
    *,
    client_key: str = "unknown",
) -> OAuthIdentity:
    """把旧客户端的第三方 Bearer 映射成 skillhub 会话身份。

    不打开 ``MARKET_LEGACY_OAUTH_BEARER_ENABLED``：厂商 token 只用于定位/创建
    服务端会话，后续鉴权走会话 TTL、空闲超时和登出吊销。``client_key`` 是厂商
    外呼校验预算的来源维度（客户端 IP）；已吊销或已有会话的请求不消耗预算。
    """
    try:
        revoked = is_provider_token_revoked(token)
        existing = None if revoked else find_session_by_provider_token(token)
    except Exception as exc:
        logger.warning("compat provider bearer store unavailable: %s", exc)
        raise _http_exception(
            status.HTTP_503_SERVICE_UNAVAILABLE,
            "会话存储暂不可用",
            error="session_store_unavailable",
        ) from exc
    if revoked:
        raise _http_exception(
            status.HTTP_401_UNAUTHORIZED,
            "Invalid or expired access token",
            error="auth_token_invalid",
            auth_error_code="SKILLHUB_AUTH_TOKEN_INVALID",
        )
    if existing:
        record = get_session(existing)
        if record:
            return _identity_from_session_record(record)

    prov = normalize_oauth_provider_header(x_oauth_provider)
    _ensure_provider_token_verifiable(token, prov, client_key)
    try:
        uid, login = await get_oauth_user_id_and_login(token, prov)
    except HTTPException as exc:
        # 厂商判定无效：记入短时负缓存，同一伪造 Bearer 在 TTL 内不再外呼。
        if exc.status_code == status.HTTP_401_UNAUTHORIZED:
            mark_provider_token_verify_failed(token, prov)
        raise
    try:
        session_token, _csrf = create_session(
            user_id=uid,
            login=login,
            name=login,
            provider=prov,
            provider_token=token,
        )
    except SessionCryptoError as exc:
        logger.error("session crypto unavailable during compat bearer mapping: %s", exc)
        raise _http_exception(
            status.HTTP_503_SERVICE_UNAVAILABLE,
            "会话加密不可用",
            error="session_crypto_unavailable",
        ) from exc
    except Exception as exc:
        logger.warning("compat provider bearer session create failed: %s", exc)
        raise _http_exception(
            status.HTTP_503_SERVICE_UNAVAILABLE,
            "会话存储暂不可用",
            error="session_store_unavailable",
        ) from exc
    record = get_session(session_token)
    if not record:
        raise _http_exception(
            status.HTTP_401_UNAUTHORIZED,
            "Invalid or expired access token",
            error="auth_token_invalid",
            auth_error_code="SKILLHUB_AUTH_TOKEN_INVALID",
        )
    return _identity_from_session_record(record)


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

    旧客户端第三方 Bearer 在开关关闭时映射为服务端会话；开关打开时保持旧行为。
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
            acting_user_provider=identity.provider,
        ),
        ip_address=client_ip,
        user_agent=ua,
        acting_user_provider=identity.provider,
    )


def _viewer_from_session_record(record: dict, uid: str, login: str) -> ViewerContext:
    """由会话记录构造访问者上下文；判断审核权限需要会话记录里的登录渠道。"""
    provider = str(record.get("provider") or "").strip() or None
    return ViewerContext(
        user_id=uid, user_login=login, is_system_admin=False, user_provider=provider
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
        if is_session_token(token):
            record = get_session(token)
            if not record:
                return anonymous
            uid = str(record.get("user_id") or "").strip()
            if uid:
                login = str(record.get("login") or "").strip() or uid
                set_user_id(uid)
                set_user_name(login)
                return _viewer_from_session_record(record, uid, login)
            return anonymous
        try:
            if settings.legacy_oauth_bearer_enabled:
                prov = normalize_oauth_provider_header(x_oauth_provider)
                uid, login = await get_oauth_user_id_and_login(token, prov)
            else:
                identity = await resolve_provider_bearer_identity(
                    token, x_oauth_provider, client_key=_provider_verify_client_key(request)
                )
                uid, login = identity.user_id, identity.login
                prov = identity.provider
            set_user_id(uid)
            set_user_name(login)
            return ViewerContext(
                user_id=uid, user_login=login, is_system_admin=False, user_provider=prov
            )
        except HTTPException:
            # 第三方 Bearer 被拒（无效/吊销）：回退 Cookie 分支（R4）。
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
                return _viewer_from_session_record(record, uid, login)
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
        if is_session_token(token):
            record = get_session(token)
            if record:
                uid = str(record.get("user_id") or "").strip()
                if uid:
                    set_user_id(uid)
            return
        try:
            if settings.legacy_oauth_bearer_enabled:
                prov = normalize_oauth_provider_header(x_oauth_provider)
                oauth_user_id = await get_oauth_user_id(token, prov)
            else:
                identity = await resolve_provider_bearer_identity(
                    token, x_oauth_provider, client_key=_provider_verify_client_key(request)
                )
                oauth_user_id = identity.user_id
            set_user_id(oauth_user_id)
            return
        except HTTPException:
            # 第三方 Bearer 被拒（无效/吊销）：回退 Cookie 分支（R4）。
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
