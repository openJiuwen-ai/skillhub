# Copyright (c) Huawei Technologies Co., Ltd. 2026. All rights reserved.

"""skillhub 自有的服务端会话存储。

OAuth 兑换成功后由后端签发不透明会话 token，浏览器只通过 HttpOnly Cookie 携带；
服务端按 ``skillhub_session:<sha256(token)>`` 保存会话记录，登出即删除，实现
bug03 要求的「登出后旧凭证立即失效」。第三方 provider access token 只保存在
服务端会话记录里（用 ``SecurityUtils`` 加密），不再下发给浏览器（bug02）。

存储复用 ``oauth_session_store.get_oauth_str_store()``：优先 Redis，无 Redis 时
退化为进程内存（仅单 worker 可用，与现有 OAuth state/pending 的行为一致）。
"""

from __future__ import annotations

import hashlib
import json
import secrets
import time
from typing import Any, Optional

from plugins_market.core.config import settings
from plugins_market.core.logging import get_logger
from plugins_market.core.oauth_session_store import get_oauth_str_store
from plugins_market.core.session_crypto import (
    SessionCryptoError,
    decrypt_session_value,
    encrypt_session_value,
)

logger = get_logger(__name__)

SESSION_KEY_PREFIX = "skillhub_session:"
# 会话 token 带固定前缀，便于在 Authorization 头中与「第三方原始 Bearer」区分。
SESSION_TOKEN_PREFIX = "skhub_sess_"
# 第三方 token -> 会话 token 的幂等索引（值为加密后的会话 token，避免 Redis 泄露直接可用）。
PROVIDER_TOKEN_INDEX_PREFIX = "skillhub_provider_token_session:"
# 登出后吊销的第三方 token（值为 "1"），TTL 覆盖厂商 token 剩余有效期。
REVOKED_PROVIDER_TOKEN_PREFIX = "skillhub_revoked_provider_token:"
_SESSION_TOKEN_BYTES = 32
_CSRF_TOKEN_BYTES = 24
# 滑动续期节流：避免每个请求都写一次 Redis。
RENEW_THROTTLE_SECONDS = 300


def session_key(token: str) -> str:
    """只保存 token 的哈希，Redis 泄露时不能直接拿去当会话使用。"""
    return f"{SESSION_KEY_PREFIX}{hashlib.sha256(token.encode('utf-8')).hexdigest()}"


def is_session_token(token: str) -> bool:
    return bool(token) and token.startswith(SESSION_TOKEN_PREFIX)


def _now() -> int:
    return int(time.time())


def _encrypt_provider_token(token: Optional[str]) -> Optional[str]:
    if not token:
        return None
    # 密钥不可用/加密失败时向上抛（fail-closed），绝不把明文当密文落库。
    ciphertext = encrypt_session_value(token)
    if ciphertext == token:
        raise SessionCryptoError("encrypted provider token equals plaintext")
    return ciphertext


def _decrypt_provider_token(ciphertext: Optional[str]) -> Optional[str]:
    if not ciphertext:
        return None
    try:
        return decrypt_session_value(ciphertext)
    except SessionCryptoError:
        logger.exception("session: decrypt provider token failed")
        return None


def _provider_token_digest(token: str) -> str:
    return hashlib.sha256(token.encode("utf-8")).hexdigest()


def _provider_token_index_key(token: str) -> str:
    return f"{PROVIDER_TOKEN_INDEX_PREFIX}{_provider_token_digest(token)}"


def _revoked_provider_token_key(token: str) -> str:
    return f"{REVOKED_PROVIDER_TOKEN_PREFIX}{_provider_token_digest(token)}"


def find_session_by_provider_token(token: str) -> Optional[str]:
    """同一第三方 token 的活跃会话幂等复用：返回既有 session token，无则 None。"""
    if not token:
        return None
    store = get_oauth_str_store()
    index_key = _provider_token_index_key(token)
    raw = store.get(index_key)
    if not raw:
        return None
    try:
        session_token = decrypt_session_value(raw)
    except SessionCryptoError:
        logger.exception("session: decrypt provider token index failed")
        store.delete(index_key)
        return None
    if not session_token or get_session(session_token, touch=True) is None:
        store.delete(index_key)
        return None
    return session_token


def is_provider_token_revoked(token: str) -> bool:
    """登出后吊销的第三方 token 不允许再次用于换票。"""
    if not token:
        return False
    return get_oauth_str_store().get(_revoked_provider_token_key(token)) is not None


def revoke_provider_token(record: dict[str, Any], *, now: Optional[int] = None) -> None:
    """登出时吊销第三方 token；TTL 取厂商剩余有效期，并受配置上限约束。"""
    token = record.get("provider_token")
    if not isinstance(token, str) or not token:
        return
    current = _now() if now is None else now
    max_ttl = max(1, int(settings.session_revoked_provider_token_max_ttl_seconds))
    expires_at = int(record.get("provider_token_expires_at") or 0)
    if expires_at > 0:
        ttl = min(max_ttl, max(1, expires_at - current))
    else:
        ttl = max_ttl
    get_oauth_str_store().set_ex(_revoked_provider_token_key(token), "1", ttl)


def delete_provider_token_index(token: Optional[str]) -> None:
    if not token:
        return
    get_oauth_str_store().delete(_provider_token_index_key(token))


def create_session(
    *,
    user_id: str,
    login: str,
    name: str,
    provider: str,
    provider_token: Optional[str] = None,
    provider_token_expires_in: Optional[int] = None,
    avatar_url: Optional[str] = None,
) -> tuple[str, str]:
    """创建服务端会话，返回 (session_token, csrf_token)。

    ``provider_token_expires_in`` 为厂商返回的 token 剩余有效秒数；登出吊销时用它
    计算吊销记录 TTL（并受配置上限约束）。
    """
    token = SESSION_TOKEN_PREFIX + secrets.token_urlsafe(_SESSION_TOKEN_BYTES)
    csrf = secrets.token_urlsafe(_CSRF_TOKEN_BYTES)
    now = _now()
    encrypted_provider_token = _encrypt_provider_token(provider_token)
    expires_in = int(provider_token_expires_in or 0)
    record = {
        "user_id": user_id,
        "login": login,
        "name": name,
        "avatar_url": avatar_url,
        "provider": provider,
        "provider_token": encrypted_provider_token,
        "provider_token_expires_at": (now + expires_in) if expires_in > 0 else None,
        "csrf": csrf,
        "created_at": now,
        "last_seen": now,
    }
    ttl = max(1, int(settings.session_ttl_seconds))
    store = get_oauth_str_store()
    store.set_ex(session_key(token), json.dumps(record, ensure_ascii=False), ttl)
    if provider_token:
        # 幂等索引：同一第三方 token 重复换票复用同一会话（值加密存储）。
        store.set_ex(
            _provider_token_index_key(provider_token),
            encrypt_session_value(token),
            ttl,
        )
    return token, csrf


def _load_record(token: str) -> Optional[dict[str, Any]]:
    if not token:
        return None
    store = get_oauth_str_store()
    key = session_key(token)
    try:
        raw = store.get(key)
    except Exception as e:
        # Redis 运行中断连等存储故障：会话不可校验时按「未登录」降级而非 500，
        # 匿名可达的浏览/下载路径继续服务；写路径（登录建会话）仍显式失败。
        logger.warning("session store read failed, degrade to anonymous key=%s: %s", key, e)
        return None
    if not raw:
        return None
    try:
        record = json.loads(raw)
    except (TypeError, ValueError):
        store.delete(key)
        return None
    if not isinstance(record, dict):
        store.delete(key)
        return None
    return record


def get_session(token: str, *, touch: bool = True) -> Optional[dict[str, Any]]:
    """读取并校验会话：绝对 TTL / 空闲超时，返回解密后的记录或 None。"""
    record = _load_record(token)
    if not record:
        return None

    now = _now()
    ttl = max(1, int(settings.session_ttl_seconds))
    idle = max(1, int(settings.session_idle_seconds))
    created_at = int(record.get("created_at") or 0)
    last_seen = int(record.get("last_seen") or 0)

    if created_at <= 0 or now >= created_at + ttl:
        delete_session(token)
        return None
    if last_seen <= 0 or now >= last_seen + idle:
        delete_session(token)
        return None

    # 续期节流窗口不能超过半个空闲超时，否则 idle < 300s 时持续活跃的用户
    # 会因 last_seen 迟迟不刷新而被误踢。
    renew_after = min(RENEW_THROTTLE_SECONDS, max(1, idle // 2))
    if touch and now - last_seen >= renew_after:
        record["last_seen"] = now
        remaining = created_at + ttl - now
        if remaining <= 0:
            delete_session(token)
            return None
        try:
            get_oauth_str_store().set_ex(
                session_key(token), json.dumps(record, ensure_ascii=False), remaining
            )
        except Exception as e:
            # 续期写失败不阻断本次请求：已读到的会话仍有效，下个请求再续。
            logger.warning("session renew failed, keep serving key=%s: %s", session_key(token), e)

    public = dict(record)
    public["provider_token"] = _decrypt_provider_token(record.get("provider_token"))
    return public


def delete_session(token: str) -> None:
    if not token:
        return
    try:
        get_oauth_str_store().delete(session_key(token))
    except Exception as e:
        # 登出与过期清理（get_session 的过期分支）失败不应把请求打成 500。
        logger.warning("session delete failed key=%s: %s", session_key(token), e)
