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


class SessionStoreUnavailableError(Exception):
    """会话存储暂不可用（Redis 断连等运行时故障）。

    供需要区分「读故障」与「会话不存在」的调用方使用（索引维护 / 登出撤销）：
    这些路径在存储故障时必须显式失败，不能把故障误判成会话已失效。
    """


# 存储故障告警节流：故障期间每个请求都打告警会造成日志风暴，
# 60 秒一条足以定位故障窗口（沿用 oauth_session_store 的告警降频先例）。
_STORE_OUTAGE_WARN_INTERVAL_SECONDS = 60.0
_last_store_outage_warn_monotonic = 0.0


def _warn_store_outage(operation: str, key: str, exc: Exception) -> None:
    global _last_store_outage_warn_monotonic
    now = time.monotonic()
    if now - _last_store_outage_warn_monotonic >= _STORE_OUTAGE_WARN_INTERVAL_SECONDS:
        _last_store_outage_warn_monotonic = now
        logger.warning("session store outage (%s key=%s): %s", operation, key, exc)
    else:
        logger.debug("session store outage suppressed (%s key=%s): %s", operation, key, exc)

SESSION_KEY_PREFIX = "skillhub_session:"
# 会话 token 带固定前缀，便于在 Authorization 头中与「第三方原始 Bearer」区分。
SESSION_TOKEN_PREFIX = "skhub_sess_"
# 第三方 token -> 会话 token 的幂等索引（值为加密后的会话 token，避免 Redis 泄露
# 直接可用）。TTL 不短于吊销记录上限，会话失效后由下一次查找清理。
PROVIDER_TOKEN_INDEX_PREFIX = "skillhub_provider_token_session:"
# 登出后吊销的第三方 token（值为 "1"），TTL 覆盖厂商 token 剩余有效期。
REVOKED_PROVIDER_TOKEN_PREFIX = "skillhub_revoked_provider_token:"
# 厂商 userinfo 校验失败的 (厂商, 第三方 token) 的短时负缓存（值为 "1"）：同一伪造 Bearer
# 在 TTL 内不再逐请求外呼厂商。
NEGATIVE_PROVIDER_TOKEN_PREFIX = "skillhub_invalid_provider_token:"
# 负缓存 TTL 取短值：厂商侧瞬时故障同样表现为校验失败，不能把可能有效的 token 长期判死。
NEGATIVE_PROVIDER_TOKEN_TTL_SECONDS = 60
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
    if not session_token or get_session(session_token, touch=True, strict=True) is None:
        store.delete(index_key)
        return None
    return session_token


def has_provider_token_index(token: str) -> bool:
    """该第三方 token 是否留有幂等索引（即在本 Hub 建立过会话）。

    只读、不清理索引：登出用它判断能否吊销厂商 token，须在
    ``find_session_by_provider_token`` 之前调用（后者会清掉已失效的索引）。
    """
    if not token:
        return False
    return get_oauth_str_store().get(_provider_token_index_key(token)) is not None


def is_provider_token_revoked(token: str) -> bool:
    """登出后吊销的第三方 token 不允许再次用于换票。"""
    if not token:
        return False
    return get_oauth_str_store().get(_revoked_provider_token_key(token)) is not None


def _negative_provider_token_key(token: str, provider: str) -> str:
    return f"{NEGATIVE_PROVIDER_TOKEN_PREFIX}{_provider_token_digest(f'{provider}:{token}')}"


def is_provider_token_verify_failed(token: str, provider: str) -> bool:
    """该第三方 token 在指定厂商下近期是否已校验失败（命中则不必再外呼厂商 userinfo）。

    按 (厂商, token) 记录：同一 token 用错厂商失败后，客户端带正确厂商重试仍要外呼。
    纯优化项：存储读故障时按未命中处理并告警，不阻断后续校验。
    """
    if not token:
        return False
    key = _negative_provider_token_key(token, provider)
    try:
        return get_oauth_str_store().get(key) is not None
    except Exception as e:
        _warn_store_outage("read", key, e)
        return False


def mark_provider_token_verify_failed(token: str, provider: str) -> None:
    """记录一次厂商 userinfo 校验失败（按厂商记的短时负缓存）；写入失败不改变本次拒绝结果。"""
    if not token:
        return
    key = _negative_provider_token_key(token, provider)
    try:
        get_oauth_str_store().set_ex(key, "1", NEGATIVE_PROVIDER_TOKEN_TTL_SECONDS)
    except Exception as e:
        _warn_store_outage("write", key, e)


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
        # 索引比会话活得久：登出靠它判断厂商 token 是否建立过会话；会话失效后
        # 索引会在下一次查找时被清理，不会让已失效的会话复活。
        index_ttl = max(ttl, int(settings.session_revoked_provider_token_max_ttl_seconds))
        store.set_ex(
            _provider_token_index_key(provider_token),
            encrypt_session_value(token),
            index_ttl,
        )
    return token, csrf


def _load_record(token: str, *, strict: bool = False) -> Optional[dict[str, Any]]:
    if not token:
        return None
    store = get_oauth_str_store()
    key = session_key(token)
    try:
        raw = store.get(key)
    except Exception as e:
        # Redis 运行中断连等存储故障：会话不可校验时按「未登录」降级而非 500，
        # 匿名可达的浏览/下载路径继续服务；写路径（登录建会话）仍显式失败。
        # strict 调用方（索引维护/登出撤销）保持显式失败：把「读故障」误判成
        # 「会话不存在」会误删幂等索引或造成登出假成功。
        if strict:
            raise SessionStoreUnavailableError("session store unavailable") from e
        _warn_store_outage("read", key, e)
        return None
    if not raw:
        return None
    try:
        record = json.loads(raw)
    except (TypeError, ValueError):
        delete_session(token)
        return None
    if not isinstance(record, dict):
        delete_session(token)
        return None
    return record


def get_session(
    token: str, *, touch: bool = True, strict: bool = False
) -> Optional[dict[str, Any]]:
    """读取并校验会话：绝对 TTL / 空闲超时，返回解密后的记录或 None。

    strict=True 时存储读故障抛 ``SessionStoreUnavailableError`` 而非返回 None，
    供不能把读故障当「会话不存在」的调用方（索引维护/登出撤销）使用。
    """
    record = _load_record(token, strict=strict)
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
            _warn_store_outage("renew", session_key(token), e)

    public = dict(record)
    public["provider_token"] = _decrypt_provider_token(record.get("provider_token"))
    return public


def delete_session(token: str) -> bool:
    """删除会话记录；返回删除是否确认落地（key 不存在的幂等删除同样返回 True）。

    存储故障时返回 False：登出撤销路径据此显式失败（撤销未落地不能对外报成功），
    过期清理等内部调用按 best-effort 忽略返回值。
    """
    if not token:
        return True
    try:
        get_oauth_str_store().delete(session_key(token))
        return True
    except Exception as e:
        _warn_store_outage("delete", session_key(token), e)
        return False
