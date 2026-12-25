# Copyright (c) Huawei Technologies Co., Ltd. 2026. All rights reserved.

"""
统一 OAuth 登录路由：内置渠道保留原协议，配置渠道通过插件适配，不落库用户表。

GitCode 文档：https://docs.gitcode.com/docs/apis/
GitHub：https://docs.github.com/en/apps/oauth-apps/building-oauth-apps/authorizing-oauth-apps
"""

from __future__ import annotations

import json
import secrets
from enum import Enum
from typing import Any
from urllib.parse import parse_qsl, urlencode, urlsplit, urlunsplit

import httpx
from fastapi import APIRouter, Header, Request, Response, status
from fastapi.responses import RedirectResponse
from plugins_market.core.auth import (
    extract_bearer_token,
    normalize_oauth_provider_header,
    resolve_oauth_identity,
    session_cookie_token,
)
from plugins_market.core.config import settings
from plugins_market.core.errors import BusinessError
from plugins_market.core.logging import get_logger
from plugins_market.core.mindagent_transport import (
    agentos_http_options, agentos_redirect_uri, current_transport, frontend_origin,
)
from plugins_market.core.oauth_flow import (
    PENDING_TTL_SECONDS,
    STATE_TTL_SECONDS,
    OAuthExtensionChannel,
    browser_binding_valid,
    clear_browser_binding,
    create_browser_binding,
    oauth_pending_key,
    oauth_state_key,
    set_browser_binding,
)
from plugins_market.core.oauth_session_store import get_oauth_str_store
from plugins_market.core.oauth_user_profile import fetch_oauth_user_profile
from plugins_market.core.rate_limit import allow_provider_token_verify, client_ip_from_scope
from plugins_market.core.session_crypto import SessionCryptoError
from plugins_market.core.session_store import (
    SessionStoreUnavailableError,
    SessionTransportMismatch,
    create_session,
    delete_provider_token_index,
    delete_session,
    find_session_by_provider_token,
    get_session,
    is_provider_token_revoked,
    is_provider_token_verify_failed,
    is_session_token,
    mark_provider_token_verify_failed,
    revoke_provider_token,
    session_key,
)
from plugins_market.core.operation_log import (
    bind_operation_actor,
    bind_operation_resource,
    complete_operation_result,
    operation_log_fields,
    safe_error_summary,
)
from plugins_market.core.review_admins import is_market_moderation_username
from plugins_market.identity_extensions.contracts import (
    AuthorizationStart,
    IdentityError,
    validate_profile,
)
from plugins_market.identity_extensions.operations import (
    ExtensionOAuthRoute,
    invoke_adapter,
    oauth_operation_context,
)
from plugins_market.schemas.common import ResponseModel
from pydantic import BaseModel, Field

logger = get_logger(__name__)

router = APIRouter(route_class=ExtensionOAuthRoute)


def _session_cookie_secure(request: Request) -> bool:
    """Secure 标志：auto 按请求 scheme；显式 true/false 覆盖（如 TLS 终止在代理）。"""
    if current_transport() == "https":
        return True
    mode = settings.session_cookie_secure
    if mode == "true":
        return True
    if mode == "false":
        return False
    return request.url.scheme == "https"


def _session_cookie_kwargs(request: Request) -> dict[str, Any]:
    return {
        "max_age": max(1, int(settings.session_ttl_seconds)),
        "path": settings.session_cookie_path,
        "secure": _session_cookie_secure(request),
        "samesite": "lax",
    }


def _set_session_cookies(
    response: Response, request: Request, session_token: str, csrf_token: str
) -> None:
    """浏览器只持有 HttpOnly 会话 Cookie；CSRF Cookie 可读，用于双提交校验。"""
    response.headers["Cache-Control"] = "no-store"
    response.set_cookie(
        settings.session_cookie_name,
        session_token,
        httponly=True,
        **_session_cookie_kwargs(request),
    )
    response.set_cookie(
        settings.session_csrf_cookie_name,
        csrf_token,
        httponly=False,
        **_session_cookie_kwargs(request),
    )


def _clear_session_cookies(response: Response, request: Request) -> None:
    """删除会话/CSRF Cookie；属性须与 set_cookie 时一致，否则浏览器可能删不掉。"""
    response.headers["Cache-Control"] = "no-store"
    secure = _session_cookie_secure(request)
    response.delete_cookie(
        settings.session_cookie_name,
        path=settings.session_cookie_path,
        secure=secure,
        httponly=True,
        samesite="lax",
    )
    response.delete_cookie(
        settings.session_csrf_cookie_name,
        path=settings.session_cookie_path,
        secure=secure,
        httponly=False,
        samesite="lax",
    )


class OAuthProvider(str, Enum):
    gitcode = "gitcode"
    github = "github"
    agentos = "agentos"


OAuthChannel = OAuthProvider | OAuthExtensionChannel


class OAuthSessionBody(BaseModel):
    """一次性 pending id（由回调重定向的 oauth_session query 给出），勿用 GET 传参以免进访问日志。"""

    session: str = Field(..., min_length=8, max_length=256)


def _state_key(provider: OAuthChannel, state: str) -> str:
    return oauth_state_key(provider.value, state)


def pending_key(provider: OAuthChannel, pending_id: str) -> str:
    return oauth_pending_key(provider.value, pending_id)


def _frontend_login_url(provider: OAuthChannel | None = None) -> str:
    base = frontend_origin(agentos=provider == OAuthProvider.agentos)
    return f"{base}/login"


# redirect_to 仅允许回环地址（RFC 8252 loopback），供本地客户端（如 jiuwenclaw
# 本地服务）接收一次性 oauth_session 回跳；网页版部署仍走默认前端 /login。
# 按 RFC 8252 §7.3 只收字面 IP：localhost 依赖 hosts/DNS 解析，可被本机
# 解析配置重定向，故不纳入白名单。
_LOOPBACK_HOSTS = {"127.0.0.1", "::1"}


def _validate_loopback_redirect(raw: str | None) -> str | None:
    """校验 redirect_to：仅 http + 回环 host，端口不限。非法返回 None。

    必须做 URL 解析后精确匹配，禁止字符串前缀判断——
    ``http://127.0.0.1.evil.com`` / ``http://127.0.0.1@evil.com`` 均以 127 开头。
    """
    if not raw:
        return None
    try:
        parts = urlsplit(raw.strip())
    except ValueError:
        return None
    if parts.scheme != "http":
        return None
    host = (parts.hostname or "").lower()
    if host not in _LOOPBACK_HOSTS:
        return None
    # 拒绝 userinfo（http://evil.com@127.0.0.1/ 的 hostname 是 127.0.0.1，
    # 但 userinfo 形态一律视为可疑构造）
    if "@" in (parts.netloc or ""):
        return None
    if not parts.path:
        return None
    return urlunsplit((parts.scheme, parts.netloc, parts.path, parts.query, parts.fragment))


def _append_query_params(url: str, extra: dict[str, str]) -> str:
    """向 url 合并 query 参数，正确处理已有 query（如 redirect_to 自带 client_state）。"""
    parts = urlsplit(url)
    merged = dict(parse_qsl(parts.query, keep_blank_values=True))
    merged.update(extra)
    return urlunsplit((parts.scheme, parts.netloc, parts.path, urlencode(merged), parts.fragment))


def _login_redirect_target(state_record: dict[str, Any] | None, provider: OAuthChannel | None = None) -> str:
    """state 记录中的合法 redirect_to，缺省回退前端 /login。"""
    redirect_to = _validate_loopback_redirect(
        state_record.get("redirect_to") if isinstance(state_record, dict) else None
    )
    return redirect_to or _frontend_login_url(provider)


def _load_state_record(raw: str | None) -> dict[str, Any] | None:
    """解析 state 存储值；旧值 "1" 或损坏 JSON 返回 None（视为无 redirect_to）。"""
    if not raw:
        return None
    try:
        data = json.loads(raw)
    except json.JSONDecodeError:
        return None
    return data if isinstance(data, dict) else None


def _redirect_error(
    message: str,
    *,
    provider: OAuthChannel | None = None,
    status_code: int | None = None,
    error_code: str | None = None,
    error_class: str | None = None,
    error_name: str | None = None,
    redirect_to: str | None = None,
) -> RedirectResponse:
    params = {"oauth_error": message}
    if status_code is not None:
        params["oauth_status"] = str(status_code)
    if error_code:
        params["oauth_error_code"] = error_code
    if error_class:
        params["oauth_error_class"] = error_class
    if error_name:
        params["oauth_error_name"] = error_name
    # redirect_to 为空时回退默认前端 /login；目标若非法由 _validate_loopback_redirect 拦下
    target = _validate_loopback_redirect(redirect_to) or _frontend_login_url(provider)
    return RedirectResponse(
        url=_append_query_params(target, params),
        status_code=302,
    )


def _provider_label(provider: OAuthChannel) -> str:
    if isinstance(provider, OAuthExtensionChannel):
        return provider.label
    if provider == OAuthProvider.agentos:
        return "AgentOS"
    if provider == OAuthProvider.github:
        return "GitHub"
    return "GitCode"


def _safe_oauth_meta(provider: OAuthChannel, *, upstream_status: int | None = None) -> dict[str, str | int]:
    meta: dict[str, str | int] = {"provider": provider.value}
    if upstream_status is not None:
        meta["upstream_status"] = upstream_status
    return meta


def _oauth_log_fields(
    provider: OAuthChannel,
    *,
    stage: str,
    result: str,
    error_code: str | None = None,
    error_class: str | None = None,
    upstream_status: int | None = None,
    error_message: str | None = None,
) -> dict[str, Any]:
    return operation_log_fields(
        stage=stage,
        result=result,
        error_code=error_code,
        error_class=error_class,
        error_message=error_message,
        provider=provider.value,
        upstream_status=upstream_status,
    )


def _assert_oauth_ready(provider: OAuthChannel) -> None:
    if isinstance(provider, OAuthExtensionChannel):
        return
    label = _provider_label(provider)
    if provider == OAuthProvider.agentos:
        if not settings.agentos_oauth_enabled:
            raise BusinessError(
                code=status.HTTP_404_NOT_FOUND,
                status_code=status.HTTP_404_NOT_FOUND,
                error="oauth_disabled",
                message="AgentOS OAuth 未启用",
                error_code="SKILLHUB_OAUTH_DISABLED",
                error_class="auth",
            )
        endpoint_urls_set = all([
            settings.agentos_oauth_authorize_url,
            settings.agentos_oauth_token_url,
            settings.agentos_auth_user_api_url,
        ])
        if not settings.agentos_oauth_client_id \
        or not settings.agentos_oauth_redirect_uri or not endpoint_urls_set:
            raise BusinessError(
                code=status.HTTP_503_SERVICE_UNAVAILABLE,
                status_code=status.HTTP_503_SERVICE_UNAVAILABLE,
                error="oauth_not_configured",
                message="AgentOS OAuth 未正确配置",
                error_code="SKILLHUB_OAUTH_NOT_CONFIGURED",
                error_class="upstream",
            )
        return
    if provider == OAuthProvider.gitcode:
        if not settings.gitcode_oauth_enabled:
            raise BusinessError(
                code=status.HTTP_404_NOT_FOUND,
                status_code=status.HTTP_404_NOT_FOUND,
                error="oauth_disabled",
                message=f"{label} OAuth 未启用",
                error_code="SKILLHUB_OAUTH_DISABLED",
                error_class="auth",
            )
        if not settings.gitcode_oauth_client_id or not settings.gitcode_oauth_redirect_uri:
            raise BusinessError(
                code=status.HTTP_503_SERVICE_UNAVAILABLE,
                status_code=status.HTTP_503_SERVICE_UNAVAILABLE,
                error="oauth_not_configured",
                message=f"{label} OAuth 未正确配置",
                error_code="SKILLHUB_OAUTH_NOT_CONFIGURED",
                error_class="upstream",
            )
        return

    if not settings.github_oauth_enabled:
        raise BusinessError(
            code=status.HTTP_404_NOT_FOUND,
            status_code=status.HTTP_404_NOT_FOUND,
            error="oauth_disabled",
            message=f"{label} OAuth 未启用",
            error_code="SKILLHUB_OAUTH_DISABLED",
            error_class="auth",
        )
    if not settings.github_oauth_client_id or not settings.github_oauth_redirect_uri:
        raise BusinessError(
            code=status.HTTP_503_SERVICE_UNAVAILABLE,
            status_code=status.HTTP_503_SERVICE_UNAVAILABLE,
            error="oauth_not_configured",
            message=f"{label} OAuth 未正确配置",
            error_code="SKILLHUB_OAUTH_NOT_CONFIGURED",
            error_class="upstream",
        )


def _redirect_from_publish_error(
    exc: BusinessError,
    *,
    provider: OAuthChannel | None = None,
    redirect_to: str | None = None,
) -> RedirectResponse:
    if provider is not None:
        logger.warning(
            "oauth callback redirect",
            **complete_operation_result(
                result="failure",
                error_code=exc.detail.get("error_code"),
                error_class=exc.detail.get("error_class"),
                error_message=safe_error_summary(
                    error_code=exc.detail.get("error_code"),
                    error_class=exc.detail.get("error_class"),
                    fallback=exc.detail.get("message") or "oauth redirect failed",
                ),
                provider=provider.value,
                http_status=exc.status_code,
            ),
        )
    return _redirect_error(
        exc.detail.get("message") or "登录处理失败",
        provider=provider,
        status_code=exc.status_code,
        error_code=exc.detail.get("error_code"),
        error_class=exc.detail.get("error_class"),
        error_name=exc.detail.get("error"),
        redirect_to=redirect_to,
    )


def _oauth_api_error(
    *,
    status_code: int,
    message: str,
    error: str,
    error_code: str,
    error_class: str | None = None,
) -> BusinessError:
    return BusinessError(
        code=status_code,
        status_code=status_code,
        error=error,
        message=message,
        error_code=error_code,
        error_class=error_class,
    )


def _oauth_store_unavailable_error(*, message: str = "会话存储暂不可用，请稍后重试") -> BusinessError:
    """登录链路 KV store 运行时故障的统一出口（fail-closed，不降级）。

    Redis 断连等存储故障期间：吊销检查不能降级为「未吊销」，state/pending
    兑换不能降级为「无效」，会话写入不能假成功——语义上必须 fail-closed；
    但应返回带错误码的 503，而不是未处理异常裸 500（对齐 !366 对已登录
    读路径降级 401 的处理口径：这里写路径显式失败）。
    """
    return _oauth_api_error(
        status_code=status.HTTP_503_SERVICE_UNAVAILABLE,
        message=message,
        error="session_store_unavailable",
        error_code="SKILLHUB_SESSION_STORE_UNAVAILABLE",
        error_class="upstream",
    )


def _oauth_store_outage_message(exc: Exception) -> str:
    """store 故障日志消息（含异常摘要，供排查 Redis 窗口）。"""
    return f"oauth session store outage: {type(exc).__name__}: {exc}"


def _oauth_redirect_error(
    message: str,
    error_code: str,
    error_class: str = "auth",
    *,
    provider: OAuthChannel | None = None,
    status_code: int = 400,
    redirect_to: str | None = None,
) -> RedirectResponse:
    exc = BusinessError(
        code=status_code,
        status_code=status_code,
        error="oauth_redirect_error",
        message=message,
        error_code=error_code,
        error_class=error_class,
    )
    return _redirect_from_publish_error(exc, provider=provider, redirect_to=redirect_to)


async def _exchange_code_for_token_json(
    client: httpx.AsyncClient, provider: OAuthProvider, code: str, *, redirect_uri: str | None = None
) -> dict:
    if provider == OAuthProvider.agentos:
        redirect_uri = redirect_uri or agentos_redirect_uri()
        logger.info(
            "oauth token exchange request",
            url=settings.agentos_oauth_token_url,
            client_id=settings.agentos_oauth_client_id,
            redirect_uri=redirect_uri,
            code_len=len(code),
        )
        token_res = await client.post(
            settings.agentos_oauth_token_url,
            data={
                "grant_type": "authorization_code",
                "code": code,
                "client_id": settings.agentos_oauth_client_id,
                "client_secret": settings.agentos_oauth_client_secret,
                "redirect_uri": redirect_uri,
            },
        )
        # 注意：响应头可能含 Set-Cookie 等敏感信息，响应正文可能含 access_token 等敏感字段，均不打印
        logger.info(
            "oauth token exchange response",
            status=token_res.status_code,
        )
    elif provider == OAuthProvider.gitcode:
        token_res = await client.post(
            settings.gitcode_oauth_token_url,
            data={
                "grant_type": "authorization_code",
                "code": code,
                "client_id": settings.gitcode_oauth_client_id,
                "client_secret": settings.gitcode_oauth_client_secret,
                "redirect_uri": settings.gitcode_oauth_redirect_uri,
            },
        )
    else:
        token_res = await client.post(
            settings.github_oauth_token_url,
            data={
                "grant_type": "authorization_code",
                "code": code,
                "client_id": settings.github_oauth_client_id,
                "client_secret": settings.github_oauth_client_secret,
                "redirect_uri": settings.github_oauth_redirect_uri,
            },
            headers={"Accept": "application/json"},
        )
    if token_res.status_code != 200:
        logger.warning(
            "oauth token exchange failed",
            **_oauth_log_fields(
                provider,
                stage="token_exchange",
                result="failure",
                error_code="SKILLHUB_OAUTH_TOKEN_EXCHANGE_FAILED",
                error_class="upstream",
                upstream_status=token_res.status_code,
            ),
        )
        raise BusinessError(
            code=502,
            status_code=502,
            error="oauth_token_exchange_failed",
            message="换取访问令牌失败，请稍后重试",
            error_code="SKILLHUB_OAUTH_TOKEN_EXCHANGE_FAILED",
            error_class="upstream",
            meta=_safe_oauth_meta(provider, upstream_status=token_res.status_code),
        )
    return token_res.json()


def resolve_oauth_provider(provider_id: str) -> OAuthProvider | OAuthExtensionChannel:
    try:
        return OAuthProvider(provider_id)
    except ValueError:
        from plugins_market.identity_extensions.registry import get_runtime_registry

        extension = get_runtime_registry().get(provider_id)
        if extension is None:
            raise _oauth_api_error(
                status_code=404,
                message="Unknown or disabled identity provider",
                error="oauth_disabled",
                error_code="SKILLHUB_OAUTH_DISABLED",
                error_class="auth",
            ) from None
        return OAuthExtensionChannel(
            extension.id, extension.display_name, extension.adapter
        )


def _builtin_authorization_url(provider: OAuthProvider, state: str) -> str:
    if provider == OAuthProvider.agentos:
        params = {
            "client_id": settings.agentos_oauth_client_id,
            "redirect_uri": agentos_redirect_uri(),
            "response_type": "code",
            "state": state,
        }
        authorize_url = settings.agentos_oauth_authorize_url
    elif provider == OAuthProvider.gitcode:
        params = {
            "client_id": settings.gitcode_oauth_client_id,
            "redirect_uri": settings.gitcode_oauth_redirect_uri,
            "response_type": "code",
            "scope": settings.gitcode_oauth_scope,
            "state": state,
        }
        authorize_url = settings.gitcode_oauth_authorize_url
    else:
        params = {
            "client_id": settings.github_oauth_client_id,
            "redirect_uri": settings.github_oauth_redirect_uri,
            "response_type": "code",
            "scope": settings.github_oauth_scope,
            "state": state,
        }
        authorize_url = settings.github_oauth_authorize_url

    return f"{authorize_url}?{urlencode(params)}"


async def _provider_authorization(
    provider: OAuthChannel, state: str
) -> AuthorizationStart:
    if isinstance(provider, OAuthExtensionChannel):
        return await invoke_adapter(
            provider.adapter, provider.value, "start_authorization", state=state
        )
    return AuthorizationStart(_builtin_authorization_url(provider, state), {})


async def _complete_provider_authorization(
    provider: OAuthChannel,
    callback_params: dict[str, str],
    state_record: dict[str, Any] | None,
    redirect_to: str | None,
) -> dict[str, Any] | RedirectResponse:
    if isinstance(provider, OAuthExtensionChannel):
        transaction = state_record.get("transaction", {})
        result = await invoke_adapter(
            provider.adapter, provider.value, "complete_authorization",
            callback_params=callback_params,
            transaction=transaction,
        )
        user = validate_profile(result.user, system_user=settings.system_admin_user)
        if not isinstance(result.access_token, str) or not result.access_token.strip():
            raise IdentityError("Missing access token")
        if (
            not isinstance(result.token_type, str)
            or result.token_type.lower() != "bearer"
        ):
            raise IdentityError("Unsupported access token type")
        return {
            "provider": provider.value,
            "access_token": result.access_token,
            "token_type": result.token_type,
            "user": user,
        }
    label = _provider_label(provider)
    code = callback_params.get("code")
    options = agentos_http_options() if provider == OAuthProvider.agentos else {}
    async with httpx.AsyncClient(timeout=30.0, **options) as client:
        token_json = await _exchange_code_for_token_json(
            client, provider, code, redirect_uri=(state_record or {}).get("agentos_redirect_uri")
        )
        access_token = token_json.get("access_token")
        if not access_token:
            return _oauth_redirect_error(
                f"{label} 未返回 access_token",
                "SKILLHUB_OAUTH_ACCESS_TOKEN_MISSING",
                "upstream",
                provider=provider,
                redirect_to=redirect_to,
            )

        u = await fetch_oauth_user_profile(provider.value, access_token)
        if not u:
            logger.warning(
                "oauth profile fetch failed",
                **_oauth_log_fields(
                    provider,
                    stage="profile_fetch",
                    result="failure",
                    error_code="SKILLHUB_OAUTH_PROFILE_FETCH_FAILED",
                    error_class="upstream",
                ),
            )
            return _oauth_redirect_error(
                f"获取 {label} 用户信息失败",
                "SKILLHUB_OAUTH_PROFILE_FETCH_FAILED",
                "upstream",
                provider=provider,
                redirect_to=redirect_to,
            )

        uid_raw = u.get("id") or ""
        uid = str(uid_raw).strip()
        if not uid:
            logger.warning(
                "oauth user id missing",
                **_oauth_log_fields(
                    provider,
                    stage="profile_validate",
                    result="failure",
                    error_code="SKILLHUB_OAUTH_USER_ID_MISSING",
                    error_class="upstream",
                ),
            )
            return _oauth_redirect_error(
                f"获取 {label} 用户信息失败",
                "SKILLHUB_OAUTH_USER_ID_MISSING",
                "upstream",
                provider=provider,
                redirect_to=redirect_to,
            )

        login = (u.get("login") or u.get("username") or "").strip() or str(
            uid_raw
        ).strip()
        display_name = (u.get("name") or "").strip() or login
        avatar = u.get("avatar_url") or u.get("avatar") or ""
        result = {
            "provider": provider.value,
            "access_token": access_token,
            "token_type": str(token_json.get("token_type") or "bearer"),
            # 厂商返回的剩余有效期，用于登出吊销记录 TTL（可能缺失）。
            "expires_in": token_json.get("expires_in"),
            "user": {
                "id": uid,
                "name": display_name,
                "login": login,
                "avatar_url": (avatar or None) if avatar else None,
            },
        }

        return result


@router.get("/oauth/{provider}/start")
async def oauth_start(provider: str, request: Request, redirect_to: str | None = None):
    """Start built-in or configured adapter authorization using one OAuth transaction flow."""
    provider = resolve_oauth_provider(provider)
    with oauth_operation_context(
        "oauth_start", extension=isinstance(provider, OAuthExtensionChannel)
    ):
        bind_operation_actor(actor_type="anonymous")
        bind_operation_resource(
            resource_type="oauth_provider", resource_id=provider.value
        )
        _assert_oauth_ready(provider)
        validated_redirect_to = _validate_loopback_redirect(redirect_to)
        if redirect_to and not validated_redirect_to:
            raise BusinessError(
                code=status.HTTP_400_BAD_REQUEST,
                status_code=status.HTTP_400_BAD_REQUEST,
                error="oauth_invalid_redirect_to",
                message="redirect_to 仅允许 http 回环地址（127.0.0.1 / ::1）",
                error_code="SKILLHUB_OAUTH_INVALID_REDIRECT_TO",
                error_class="validation",
            )
        state = secrets.token_urlsafe(32)
        record = {"redirect_to": validated_redirect_to}
        if provider == OAuthProvider.agentos and current_transport() is not None:
            record["agentos_redirect_uri"] = agentos_redirect_uri()
        binding = None
        try:
            authorization = await _provider_authorization(provider, state)
            if isinstance(provider, OAuthExtensionChannel):
                callback_path = f"/api/v1/auth/oauth/{provider.value}/callback"
                binding, browser_record = create_browser_binding(
                    authorization.callback_uri, callback_path
                )
                record.update(browser_record)
                record["transaction"] = authorization.transaction
        except IdentityError:
            logger.warning(
                "oauth start failed",
                **complete_operation_result(
                    result="failure",
                    provider=provider.value,
                    error_code="SKILLHUB_OAUTH_REQUEST_FAILED",
                    error_class="upstream",
                ),
            )
            raise _oauth_api_error(
                status_code=502,
                message="Cannot connect to identity service",
                error="oauth_request_failed",
                error_code="SKILLHUB_OAUTH_REQUEST_FAILED",
                error_class="upstream",
            ) from None
        try:
            get_oauth_str_store().set_ex(
                _state_key(provider, state),
                json.dumps(record, ensure_ascii=False),
                STATE_TTL_SECONDS,
            )
        except Exception as exc:
            # state 写失败则不发起跳转：带病跳到厂商再回来只会得到
            # 「状态无效」，不如在站内直接报存储不可用。
            logger.warning(_oauth_store_outage_message(exc))
            raise _oauth_store_unavailable_error() from exc
        response = None
        if binding is not None:
            response = RedirectResponse(url=authorization.url, status_code=302)
            set_browser_binding(response, request, state, binding, record)
        logger.info(
            "oauthstart",
            **complete_operation_result(result="success", provider=provider.value),
        )
        return (
            response
            if response is not None
            else RedirectResponse(url=authorization.url, status_code=302)
        )


async def _oauth_callback_response(
    provider, request: Request, callback_params: dict, store, preview
):
    code = callback_params.get("code")
    state = callback_params.get("state")
    error = callback_params.get("error")
    error_description = callback_params.get("error_description")
    extension = isinstance(provider, OAuthExtensionChannel)
    redirect_to = None

    def _peek_redirect_to(state_value):
        if not state_value:
            return None
        record = _load_state_record(store.get(_state_key(provider, state_value)))
        return _validate_loopback_redirect(
            record.get("redirect_to") if isinstance(record, dict) else None
        )

    try:
        _assert_oauth_ready(provider)
    except BusinessError as exc:
        return _redirect_from_publish_error(
            exc, provider=provider, redirect_to=_peek_redirect_to(state)
        )
    if error and not extension:
        return _oauth_redirect_error(
            error_description or error or "授权已取消",
            "SKILLHUB_OAUTH_AUTHORIZATION_REJECTED",
            provider=provider,
            redirect_to=_peek_redirect_to(state),
        )
    if not state or (not code and not extension):
        return _oauth_redirect_error(
            "缺少授权参数",
            "SKILLHUB_OAUTH_MISSING_CODE_OR_STATE",
            "validation",
            provider=provider,
            redirect_to=_peek_redirect_to(state),
        )
    if extension and not browser_binding_valid(request, state, preview):
        return _oauth_redirect_error(
            "Invalid or expired login state",
            "SKILLHUB_OAUTH_STATE_INVALID",
            provider=provider,
        )
    try:
        raw_state = store.get_del(_state_key(provider, state))
    except Exception as exc:
        # 回读 state 失败（Redis 运行中断连）：code 是一次性的且已被消费，
        # 无法安全重放，引导用户重新登录；fail-closed 不降级为「state 无效」
        # 以免误导排查方向。
        logger.warning(_oauth_store_outage_message(exc))
        return _oauth_redirect_error(
            "登录状态存储暂不可用，请稍后重试",
            "SKILLHUB_SESSION_STORE_UNAVAILABLE",
            "upstream",
            provider=provider,
            status_code=503,
            redirect_to=redirect_to,
        )
    if not raw_state:
        return _oauth_redirect_error(
            "状态无效或已过期，请重新登录",
            "SKILLHUB_OAUTH_STATE_INVALID",
            provider=provider,
        )
    state_record = _load_state_record(raw_state)
    if (provider == OAuthProvider.agentos and current_transport() is not None
            and (state_record or {}).get("agentos_redirect_uri") != agentos_redirect_uri()):
        return _oauth_redirect_error(
            "登录入口不一致，请重新登录", "SKILLHUB_OAUTH_STATE_INVALID", provider=provider,
        )
    if extension and not browser_binding_valid(request, state, state_record):
        return _oauth_redirect_error(
            "Invalid or expired login state",
            "SKILLHUB_OAUTH_STATE_INVALID",
            provider=provider,
        )
    if isinstance(state_record, dict):
        redirect_to = _validate_loopback_redirect(state_record.get("redirect_to"))
    try:
        if error:
            raise IdentityError("Authorization rejected")
        result = await _complete_provider_authorization(
            provider, callback_params, state_record, redirect_to
        )
        if isinstance(result, RedirectResponse):
            return result
        user = result.get("user", {})
        bind_operation_actor(
            actor_id=user.get("id"),
            actor_name=user.get("name"),
            actor_type="oauth_user",
        )
        pending = secrets.token_urlsafe(24)
        if provider == OAuthProvider.agentos and current_transport() is not None:
            result["agentos_redirect_uri"] = state_record["agentos_redirect_uri"]
        store.set_ex(
            pending_key(provider, pending),
            json.dumps(result, ensure_ascii=False),
            PENDING_TTL_SECONDS,
        )
        logger.info(
            "oauthcallback",
            **complete_operation_result(
                result="success",
                provider=provider.value,
                user_id=user.get("id"),
            ),
        )
        return RedirectResponse(
            url=_append_query_params(
                _login_redirect_target({"redirect_to": redirect_to}, provider),
                {"oauth_session": pending, "oauth_provider": provider.value},
            ),
            status_code=302,
        )
    except IdentityError:
        return _oauth_redirect_error(
            "Identity authentication failed; please sign in again",
            "SKILLHUB_OAUTH_AUTHENTICATION_FAILED",
            "upstream",
            provider=provider,
            status_code=502,
            redirect_to=redirect_to,
        )
    except BusinessError as exc:
        return _redirect_from_publish_error(
            exc, provider=provider, redirect_to=redirect_to
        )
    except httpx.RequestError:
        if not extension:
            logger.warning(
                "oauth request failed",
                **_oauth_log_fields(
                    provider,
                    stage="request",
                    result="failure",
                    error_code="SKILLHUB_OAUTH_REQUEST_FAILED",
                    error_class="upstream",
                    error_message=safe_error_summary(
                        error_code="SKILLHUB_OAUTH_REQUEST_FAILED",
                        error_class="upstream",
                        fallback="oauth request failed",
                    ),
                ),
            )
        return _oauth_redirect_error(
            "连接 OAuth 服务失败，请检查网络",
            "SKILLHUB_OAUTH_REQUEST_FAILED",
            "upstream",
            provider=provider,
            redirect_to=redirect_to,
        )
    except Exception:
        if extension:
            return _oauth_redirect_error(
                "Identity authentication failed; please sign in again",
                "SKILLHUB_INTERNAL_UNEXPECTED",
                "internal",
                provider=provider,
                status_code=500,
                redirect_to=redirect_to,
            )
        logger.exception(
            "oauth callback failed",
            **_oauth_log_fields(
                provider,
                stage="callback",
                result="failure",
                error_code="SKILLHUB_INTERNAL_UNEXPECTED",
                error_class="internal",
                error_message=safe_error_summary(
                    error_code="SKILLHUB_INTERNAL_UNEXPECTED",
                    error_class="internal",
                    fallback="oauth callback failed",
                ),
            ),
        )
        logger.warning(
            "oauth callback redirect",
            **complete_operation_result(
                result="failure",
                error_code="SKILLHUB_INTERNAL_UNEXPECTED",
                error_class="internal",
                error_message=safe_error_summary(
                    error_code="SKILLHUB_INTERNAL_UNEXPECTED",
                    error_class="internal",
                    fallback="oauth callback failed",
                ),
                provider=provider.value,
                http_status=500,
            ),
        )
        return _redirect_error(
            "登录处理失败",
            provider=provider,
            status_code=500,
            error_code="SKILLHUB_INTERNAL_UNEXPECTED",
            error_class="internal",
            error_name="internal_error",
            redirect_to=redirect_to,
        )


@router.get("/oauth/{provider}/callback")
async def oauth_callback(
    provider: str,
    request: Request,
    code: str | None = None,
    state: str | None = None,
    error: str | None = None,
    error_description: str | None = None,
):
    """Consume one OAuth transaction, execute its protocol and return a one-use session."""
    provider = resolve_oauth_provider(provider)
    with oauth_operation_context(
        "oauth_callback", extension=isinstance(provider, OAuthExtensionChannel)
    ):
        bind_operation_actor(actor_type="anonymous")
        bind_operation_resource(
            resource_type="oauth_provider", resource_id=provider.value
        )
        store = get_oauth_str_store()
        preview = None
        if (
            isinstance(provider, OAuthExtensionChannel)
            and state
            and 8 <= len(state) <= 256
        ):
            preview = _load_state_record(store.get(_state_key(provider, state)))
        params = dict(request.query_params)
        for name, value in {
            "code": code,
            "state": state,
            "error": error,
            "error_description": error_description,
        }.items():
            if value is not None:
                params[name] = value
        response = await _oauth_callback_response(
            provider, request, params, store, preview
        )
        if isinstance(provider, OAuthExtensionChannel):
            clear_browser_binding(response, state or "", preview)
        return response


@router.post("/oauth/{provider}/session", response_model=ResponseModel[dict])
async def oauth_session_exchange(
    provider: str,
    body: OAuthSessionBody,
    request: Request,
    response: Response,
):
    """前端用 oauth_session 一次性兑换出 skillhub 会话 Cookie。

    第三方 access_token 只保存在服务端会话里（加密），不再返回客户端（bug02）；
    登出时删除服务端会话即可立即失效（bug03）。

    浏览器请求带 Origin，响应体仍只给用户信息。旧版 jiuwenswarm 服务端兑换
    不带 Origin，且只读取 body ``access_token``，因此对该类请求额外返回
    skillhub 会话 token（``skhub_sess_...``），不是厂商 token。
    """
    provider = resolve_oauth_provider(provider)
    with oauth_operation_context(
        "oauth_session_exchange", extension=isinstance(provider, OAuthExtensionChannel)
    ):
        bind_operation_actor(actor_type="anonymous")
        bind_operation_resource(resource_type="oauth_provider", resource_id=provider.value)
        _assert_oauth_ready(provider)
        store = get_oauth_str_store()
        key = pending_key(provider, body.session)
        # 原子取出并删除：pending 是一次性令牌，并发兑换时只有一个请求能拿到值，
        # 其余拿到 None 视为已过期/无效，消除 get-then-delete 的 TOCTOU 竞态（F-57）。
        try:
            raw = store.get_del(key)
        except Exception as exc:
            # pending 一次性令牌兑换期 store 故障：fail-closed 503。
            # 值已在原子取出时删除的场景属极小概率双输（token 已消费但会话
            # 未建立），用户走完整重登即可，无安全残留。
            logger.warning(_oauth_store_outage_message(exc))
            raise _oauth_store_unavailable_error() from exc
        if not raw:
            raise _oauth_api_error(
                status_code=status.HTTP_400_BAD_REQUEST,
                message="会话已过期或无效",
                error="oauth_session_expired",
                error_code="SKILLHUB_OAUTH_SESSION_EXPIRED",
                error_class="auth",
            )
        try:
            data = json.loads(raw)
        except json.JSONDecodeError:
            raise _oauth_api_error(
                status_code=status.HTTP_400_BAD_REQUEST,
                message="会话数据无效",
                error="oauth_session_invalid",
                error_code="SKILLHUB_OAUTH_SESSION_INVALID",
                error_class="validation",
            ) from None
        if not isinstance(data, dict):
            raise _oauth_api_error(
                status_code=status.HTTP_400_BAD_REQUEST,
                message="会话数据无效",
                error="oauth_session_invalid",
                error_code="SKILLHUB_OAUTH_SESSION_INVALID",
                error_class="validation",
            )
        if (provider == OAuthProvider.agentos and current_transport() is not None
                and data.get("agentos_redirect_uri") != agentos_redirect_uri()):
            raise _oauth_api_error(
                status_code=400, message="登录入口不一致，请重新登录", error="oauth_session_invalid",
                error_code="SKILLHUB_OAUTH_SESSION_INVALID", error_class="auth",
            )
        if data.get("provider") != provider.value:
            raise _oauth_api_error(
                status_code=status.HTTP_400_BAD_REQUEST,
                message="会话与登录渠道不一致",
                error="oauth_provider_mismatch",
                error_code="SKILLHUB_OAUTH_PROVIDER_MISMATCH",
                error_class="validation",
            )
        user = data.get("user") if isinstance(data.get("user"), dict) else {}
        user_id = str(user.get("id") or "").strip()
        if not user_id:
            raise _oauth_api_error(
                status_code=status.HTTP_400_BAD_REQUEST,
                message="会话用户信息无效",
                error="oauth_session_invalid",
                error_code="SKILLHUB_OAUTH_SESSION_INVALID",
                error_class="validation",
            )
        login = (user.get("login") or user.get("username") or "").strip() or user_id
        name = (user.get("name") or "").strip() or login
        avatar = user.get("avatar_url") or user.get("avatar") or None
        provider_token = data.get("access_token")
        if not isinstance(provider_token, str) or not provider_token.strip():
            provider_token = None

        try:
            expires_in = int(data.get("expires_in") or 0)
        except (TypeError, ValueError):
            expires_in = 0
        try:
            session_token, csrf_token = create_session(
                user_id=user_id,
                login=login,
                name=name,
                provider=provider.value,
                provider_token=provider_token,
                provider_token_expires_in=expires_in or None,
                avatar_url=avatar,
            )
        except SessionCryptoError as exc:
            logger.error("session crypto unavailable during oauth session exchange: %s", exc)
            raise _oauth_api_error(
                status_code=status.HTTP_503_SERVICE_UNAVAILABLE,
                message="会话加密不可用，登录失败",
                error="session_crypto_unavailable",
                error_code="SKILLHUB_SESSION_CRYPTO_UNAVAILABLE",
                error_class="internal",
            ) from exc
        except Exception as exc:
            # create_session 内 KV 写入故障（Redis 断连）：fail-closed 503，
            # 不发会话 Cookie、不报成功——避免「登录成功但会话即刻失效」。
            logger.warning(_oauth_store_outage_message(exc))
            raise _oauth_store_unavailable_error() from exc
        _set_session_cookies(response, request, session_token, csrf_token)
        bind_operation_actor(actor_id=user_id, actor_name=name, actor_type="oauth_user")
        logger.info(
            "oauthsession exchange",
            **complete_operation_result(
                result="success",
                provider=provider.value,
            ),
        )
        data = {
            "provider": provider.value,
            "user": {
                "id": user_id,
                "name": name,
                "login": login,
                "avatar_url": avatar,
            },
        }
        if not (request.headers.get("origin") or "").strip():
            data["access_token"] = session_token
            data["token"] = session_token
            data["token_type"] = "Bearer"
        return ResponseModel(code=200, message="ok", data=data)


@router.post("/logout", response_model=ResponseModel[dict])
async def oauth_logout(
    request: Request,
    response: Response,
    authorization: str | None = Header(None),
):
    """登出：删除服务端会话、吊销第三方 token 并清除会话 Cookie；幂等。

    - Cookie 会话与 skillhub 会话 Bearer 同时存在时两者都删除（R5）；
    - 会话内保存的第三方 token 写入吊销表，``/auth/token`` 不再接受它换票（R3）；
    - 旧客户端直接带厂商 token 登出时同样吊销该 token：即使它已没有活跃会话
      （空闲超时过期、索引丢失），也不会在登出后立刻重新映射成会话；
    - legacy 第三方 token 的厂商侧吊销仍依赖 AgentOS，skillhub 只能保证本服务拒绝。
    """
    cookie_token = session_cookie_token(request)
    bearer = extract_bearer_token(authorization)
    bearer_token = bearer if bearer and is_session_token(bearer) else None
    if bearer and not bearer_token:
        try:
            bearer_token = find_session_by_provider_token(bearer)
            if not bearer_token:
                # 没有可撤销的活跃会话，仍吊销厂商 token 本身，否则同一 token 可以
                # 立刻重新映射成会话，登出形同未登出。
                revoke_provider_token({"provider_token": bearer})
        except SessionTransportMismatch:
            raise _oauth_api_error(
                status_code=401, message="登录入口不一致，请重新登录", error="auth_token_invalid",
                error_code="SKILLHUB_AUTH_TOKEN_INVALID",
            ) from None
        except Exception as exc:
            logger.warning(_oauth_store_outage_message(exc))
            raise _oauth_store_unavailable_error() from exc
    # 登出不校验 CSRF：它只降低权限，且必须保证任何情况下都能清掉服务端会话。
    tokens = [t for t in (cookie_token, bearer_token) if t]
    # 撤销必须落地才算登出成功：读会话（strict，区分「存储故障」与「会话不存在」）、
    # 吊销第三方 token、删幂等索引、删会话记录，任一步存储故障都不能对外报成功，
    # 也不清浏览器 Cookie——让用户在存储恢复后重试，避免「假登出」留下仍可鉴权的
    # 服务端会话与未吊销的第三方 token。
    revoked = True
    for token in dict.fromkeys(tokens):
        try:
            record = get_session(token, touch=False, strict=True)
            if record:
                revoke_provider_token(record)
                delete_provider_token_index(record.get("provider_token"))
        except SessionTransportMismatch:
            continue
        except Exception as exc:
            logger.warning(
                "oauth logout revoke incomplete key=%s: %s", session_key(token), exc
            )
            revoked = False
            continue
        if not delete_session(token):
            revoked = False
    if not revoked:
        raise BusinessError(
            code=status.HTTP_503_SERVICE_UNAVAILABLE,
            status_code=status.HTTP_503_SERVICE_UNAVAILABLE,
            error="logout_revocation_incomplete",
            message="存储暂不可用，登出未完成，请稍后重试",
            error_code="SKILLHUB_LOGOUT_REVOCATION_INCOMPLETE",
            error_class="upstream",
        )
    _clear_session_cookies(response, request)
    logger.info(
        "oauthlogout",
        **complete_operation_result(result="success"),
    )
    return ResponseModel(code=200, message="ok", data={})


@router.post("/token", response_model=ResponseModel[dict])
async def exchange_session_token(
    request: Request,
    authorization: str | None = Header(None),
    x_oauth_provider: str | None = Header(None, alias="X-OAuth-Provider"),
):
    """CLI/API 换票口：用第三方 OAuth access_token 换取 skillhub 会话 Bearer。

    定位：这是 CLI（``agentichub publish/delete`` 的 ``--token`` /
    ``OPENJIUWEN_USER_TOKEN``）升级后的登录入口，**不是**浏览器登录入口——浏览器
    走 ``/oauth/{provider}/start`` + cookie 会话。第三方 token 只用于本次校验，
    返回的 skillhub 会话 token 由服务端管理、可登出失效，调用方后续把它放进
    ``Authorization``。该端点显式接受第三方 token，不受
    ``MARKET_LEGACY_OAUTH_BEARER_ENABLED`` 影响。

    安全边界：
    - 登出时写吊销表（sha256(token)，TTL 取厂商剩余有效期并受配置上限约束），
      命中吊销的 token 拒绝换票；
    - 同一第三方 token 的活跃会话幂等复用，避免重复换票堆积会话；
    - 厂商 userinfo 外呼受短时负缓存与按客户端 IP 的预算约束，伪造 token 不会逐请求外呼
      （与兼容 Bearer 映射共用，见 ``MARKET_SESSION_PROVIDER_TOKEN_VERIFY_PER_MINUTE``）。
    """
    raw_token = extract_bearer_token(authorization)
    if not raw_token:
        raise _oauth_api_error(
            status_code=status.HTTP_401_UNAUTHORIZED,
            message="Missing or invalid Authorization",
            error="auth_header_missing",
            error_code="SKILLHUB_AUTH_HEADER_MISSING",
        )
    if is_session_token(raw_token):
        raise _oauth_api_error(
            status_code=status.HTTP_400_BAD_REQUEST,
            message="已经是一个 skillhub 会话 token，无需再次兑换",
            error="session_token_already",
            error_code="SKILLHUB_SESSION_TOKEN_ALREADY",
            error_class="validation",
        )
    try:
        revoked_hit = is_provider_token_revoked(raw_token)
    except Exception as exc:
        # 吊销检查是安全边界：store 故障时绝不能降级为「未吊销」，fail-closed 503。
        logger.warning(_oauth_store_outage_message(exc))
        raise _oauth_store_unavailable_error() from exc
    if revoked_hit:
        raise _oauth_api_error(
            status_code=status.HTTP_401_UNAUTHORIZED,
            message="Token has been revoked; sign in again to get a new token",
            error="provider_token_revoked",
            error_code="SKILLHUB_PROVIDER_TOKEN_REVOKED",
        )
    try:
        existing = find_session_by_provider_token(raw_token)
    except SessionTransportMismatch:
        raise _oauth_api_error(
            status_code=401, message="登录入口不一致，请重新登录", error="auth_token_invalid",
            error_code="SKILLHUB_AUTH_TOKEN_INVALID",
        ) from None
    except Exception as exc:
        # 幂等索引查找走 strict 读（区分故障与不存在）：故障同样 fail-closed 503，
        # 不能当「无既有会话」走新交换（那会在故障窗口绕过会话复用约束）。
        logger.warning(_oauth_store_outage_message(exc))
        raise _oauth_store_unavailable_error() from exc
    if existing:
        record = get_session(existing, touch=True)
        if record:
            prov = str(record.get("provider") or "").strip() or normalize_oauth_provider_header(
                x_oauth_provider
            )
            gid = str(record.get("user_id") or "").strip()
            login = str(record.get("login") or "").strip() or gid
            name = str(record.get("name") or "").strip() or login
            logger.info(
                "oauthtoken exchange",
                **complete_operation_result(
                    result="success", provider=prov, user_id=gid, reused=True
                ),
            )
            return ResponseModel(
                code=200,
                message="ok",
                data={
                    "token": existing,
                    "token_type": "Bearer",
                    "expires_in": max(1, int(settings.session_ttl_seconds)),
                    "provider": prov,
                    "user": {
                        "id": gid,
                        "name": name,
                        "login": login,
                        "avatar_url": record.get("avatar_url"),
                    },
                },
            )
    prov = normalize_oauth_provider_header(x_oauth_provider)
    # 与兼容 Bearer 映射（core/auth.py）共用同一道外呼护栏：负缓存 + 来源预算。
    if is_provider_token_verify_failed(raw_token):
        raise _oauth_api_error(
            status_code=status.HTTP_401_UNAUTHORIZED,
            message="Invalid or expired token",
            error="auth_token_invalid",
            error_code="SKILLHUB_AUTH_TOKEN_INVALID",
        )
    verify_limit = int(settings.session_provider_token_verify_per_minute)
    verify_client = client_ip_from_scope(
        request.scope, trust_forwarded=settings.rate_limit_trust_forwarded
    )
    if not allow_provider_token_verify(verify_client, limit_per_minute=verify_limit):
        raise _oauth_api_error(
            status_code=status.HTTP_429_TOO_MANY_REQUESTS,
            message="请求过于频繁，请稍后再试",
            error="rate_limited",
            error_code="SKILLHUB_AUTH_RATE_LIMITED",
        )
    profile = await fetch_oauth_user_profile(prov, raw_token)
    if not profile:
        mark_provider_token_verify_failed(raw_token)
        raise _oauth_api_error(
            status_code=status.HTTP_401_UNAUTHORIZED,
            message="Invalid or expired token",
            error="auth_token_invalid",
            error_code="SKILLHUB_AUTH_TOKEN_INVALID",
        )
    gid = str(profile.get("id") or "").strip()
    if not gid:
        raise _oauth_api_error(
            status_code=status.HTTP_401_UNAUTHORIZED,
            message="Invalid or expired token",
            error="auth_token_invalid",
            error_code="SKILLHUB_AUTH_TOKEN_INVALID",
        )
    login = (profile.get("login") or profile.get("username") or "").strip() or gid
    name = (profile.get("name") or "").strip() or login
    avatar = profile.get("avatar_url") or profile.get("avatar") or None
    try:
        session_token, _csrf = create_session(
            user_id=gid,
            login=login,
            name=name,
            provider=prov,
            provider_token=raw_token,
            avatar_url=avatar,
        )
    except SessionCryptoError as exc:
        logger.error("session crypto unavailable during token exchange: %s", exc)
        raise _oauth_api_error(
            status_code=status.HTTP_503_SERVICE_UNAVAILABLE,
            message="会话加密不可用，换票失败",
            error="session_crypto_unavailable",
            error_code="SKILLHUB_SESSION_CRYPTO_UNAVAILABLE",
            error_class="internal",
        ) from exc
    except Exception as exc:
        # create_session 内 KV 写入故障（Redis 断连）：fail-closed 503（同 /session 口径）。
        logger.warning(_oauth_store_outage_message(exc))
        raise _oauth_store_unavailable_error() from exc
    logger.info(
        "oauthtoken exchange",
        **complete_operation_result(result="success", provider=prov, user_id=gid),
    )
    return ResponseModel(
        code=200,
        message="ok",
        data={
            "token": session_token,
            "token_type": "Bearer",
            "expires_in": max(1, int(settings.session_ttl_seconds)),
            "provider": prov,
            "user": {
                "id": gid,
                "name": name,
                "login": login,
                "avatar_url": avatar,
            },
        },
    )


@router.get("/me", response_model=ResponseModel[dict])
async def auth_me(
    request: Request,
    authorization: str | None = Header(None),
    x_oauth_provider: str | None = Header(None, alias="X-OAuth-Provider"),
):
    """返回当前登录用户信息：优先服务端会话 Cookie / 会话 Bearer，兼容 legacy Bearer。"""
    cookie_token = session_cookie_token(request)
    bearer = extract_bearer_token(authorization) or ""
    compat_provider_bearer = bool(
        bearer
        and not is_session_token(bearer)
        and not settings.legacy_oauth_bearer_enabled
    )
    if cookie_token or is_session_token(bearer) or compat_provider_bearer:
        identity = await resolve_oauth_identity(
            request, authorization, x_oauth_provider, enforce_csrf=False
        )
        prov = identity.provider or normalize_oauth_provider_header(x_oauth_provider)
        extension = prov not in ("gitcode", "github", "agentos")
        with oauth_operation_context("oauth_me", extension=extension):
            gid = identity.user_id
            login = identity.login
            name = identity.name or login
            bind_operation_resource(resource_type="oauth_provider", resource_id=prov)
            bind_operation_actor(actor_id=gid, actor_name=name, actor_type="oauth_user")
            logger.info(
                "oauthme",
                **complete_operation_result(result="success", provider=prov, user_id=gid),
            )
            return ResponseModel(
                code=200,
                message="ok",
                data={
                    "id": gid,
                    "name": name,
                    "login": login,
                    "avatar_url": identity.avatar_url,
                    "provider": prov,
                    "is_market_moderation_admin": is_market_moderation_username(login),
                    # 前端从 /auth/me 获取 CSRF Cookie 名，不再硬编码（R5）。
                    "csrf_cookie_name": settings.session_csrf_cookie_name,
                },
            )

    extension = (x_oauth_provider or "").strip().lower() not in (
        "", "gitcode", "github", "agentos",
    )
    with oauth_operation_context("oauth_me", extension=extension):
        bind_operation_actor(actor_type="anonymous" if extension else "oauth_user")
        if not bearer:
            raise _oauth_api_error(
                status_code=status.HTTP_401_UNAUTHORIZED,
                message="Missing or invalid Authorization",
                error="auth_header_missing",
                error_code="SKILLHUB_AUTH_HEADER_MISSING",
            )
        if not settings.legacy_oauth_bearer_enabled:
            raise _oauth_api_error(
                status_code=status.HTTP_401_UNAUTHORIZED,
                message="Invalid or expired token",
                error="auth_token_invalid",
                error_code="SKILLHUB_AUTH_TOKEN_INVALID",
            )
        prov = normalize_oauth_provider_header(x_oauth_provider)
        bind_operation_resource(resource_type="oauth_provider", resource_id=prov)
        profile = await fetch_oauth_user_profile(prov, bearer)
        if not profile:
            raise _oauth_api_error(
                status_code=status.HTTP_401_UNAUTHORIZED,
                message="Invalid or expired token",
                error="auth_token_invalid",
                error_code="SKILLHUB_AUTH_TOKEN_INVALID",
            )
        gid = str(profile.get("id") or "").strip()
        if not gid:
            raise _oauth_api_error(
                status_code=status.HTTP_401_UNAUTHORIZED,
                message="Invalid or expired token",
                error="auth_token_invalid",
                error_code="SKILLHUB_AUTH_TOKEN_INVALID",
            )
        login = (profile.get("login") or profile.get("username") or "").strip() or gid
        name = (profile.get("name") or "").strip() or login
        bind_operation_actor(actor_id=gid, actor_name=name, actor_type="oauth_user")
        logger.info("oauthme", **complete_operation_result(result="success", provider=prov, user_id=gid))
        return ResponseModel(
            code=200,
            message="ok",
            data={
                "id": gid,
                "name": name,
                "login": login,
                "avatar_url": profile.get("avatar_url") or profile.get("avatar"),
                "provider": prov,
                "is_market_moderation_admin": is_market_moderation_username(login),
                # 前端从 /auth/me 获取 CSRF Cookie 名，不再硬编码（R5）。
                "csrf_cookie_name": settings.session_csrf_cookie_name,
            },
        )
