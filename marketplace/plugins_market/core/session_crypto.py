# Copyright (c) Huawei Technologies Co., Ltd. 2026. All rights reserved.

"""会话层专用加密：解析独立主密钥并加密会话内的第三方凭证。

与全局 ``SecurityUtils`` 解耦，避免改变其「未配置密钥则明文透传」的既有行为：

1. 优先使用环境变量 ``SERVER_AES_MASTER_KEY``，按部署形态二选一解析：
   - KMS 模式（``HUAWEICLOUD_KMS_ENABLED`` 开启）：该变量存 KMS 加密的根密钥密文，
     委托 ``SecurityUtils`` 解密出 32 字节根密钥（与 Redis/S3 密钥解密同源同形态）；
   - 本地 AES 模式：该变量为 Base64 编码的 32 字节裸密钥，直接解码校验；
2. 未配置时，读取/创建会话层专用密钥文件（默认 marketplace 数据目录，0600）；
3. 密钥文件不可读写时抛 :class:`SessionCryptoError`，调用方 fail-closed（登录失败）。

同一主机上的多个 worker 共享同一密钥文件即可复用；多主机/多副本部署必须显式
配置共享的 ``SERVER_AES_MASTER_KEY``，不能依赖本地文件。
"""

from __future__ import annotations

import base64
import os
import threading
import time
from pathlib import Path
from typing import Optional

from cryptography.hazmat.primitives.ciphers.aead import AESGCM

from common.security.security_utils import SecurityUtils, read_raw_secret
from plugins_market.core.config import settings
from plugins_market.core.logging import get_logger

logger = get_logger(__name__)

SESSION_MASTER_KEY_BYTES = 32
_SALT_LEN = 16
_NONCE_LEN = 12
_TAG_LEN = 16
# 并发首次创建密钥文件时，等待先创建者写完的时长。
_KEY_FILE_WAIT_SECONDS = 2.0

_key_lock = threading.Lock()
_cached_key: Optional[bytes] = None
# KMS 解析失败负缓存窗口：故障期快速失败，避免逐请求重复发起 IAM/KMS
# 远程调用（单次超时最长约 40s）造成线程串行排队放大（检视 P2 修复）。
_KMS_FAILURE_NEGATIVE_TTL_SECONDS = 10.0
_kms_negative_cache_until = 0.0


class SessionCryptoError(RuntimeError):
    """会话层密钥不可用或加密失败；调用方应 fail-closed。"""


def _key_file_path() -> Path:
    raw = (settings.session_master_key_file or "").strip()
    if raw:
        return Path(raw)
    # config.py -> core -> plugins_market -> marketplace
    return Path(__file__).resolve().parents[2] / "data" / "session_master_key"


def _kms_enabled() -> bool:
    """读取 HUAWEICLOUD_KMS_ENABLED（与 SecurityUtils 环境判定同语义）。"""
    raw = (os.getenv("HUAWEICLOUD_KMS_ENABLED") or "").strip().lower()
    return raw in {"1", "true", "yes", "on"}


def _note_kms_resolution_failure() -> None:
    """记录 KMS 解析失败时间点（短 TTL 负缓存，故障期快速失败）。"""
    global _kms_negative_cache_until
    _kms_negative_cache_until = time.monotonic() + _KMS_FAILURE_NEGATIVE_TTL_SECONDS


def _load_kms_root_key() -> bytes:
    """KMS 模式下经 SecurityUtils 解密根密钥。

    KMS 部署中 ``SERVER_AES_MASTER_KEY`` 存放的是 KMS 加密的根密钥密文（Base64
    解码后远长于 32 字节），不能按裸密钥解析；``SecurityUtils`` 会经华为云 KMS
    解出 32 字节根密钥。实例化失败（KMS 网络/凭据/密文损坏）转
    :class:`SessionCryptoError`，调用方 fail-closed；失败打点进短 TTL 负缓存。
    """
    utils: Optional[SecurityUtils] = None
    try:
        utils = SecurityUtils()
        key = utils.get_initialized_master_key()
    except Exception as exc:
        _note_kms_resolution_failure()
        raise SessionCryptoError(
            f"cannot resolve SERVER_AES_MASTER_KEY via KMS: {exc}"
        ) from exc
    finally:
        if utils is not None:
            try:
                utils.clear_sensitive_state()
            except Exception:
                # best-effort 清理，不掩盖原始解析异常。
                pass
    if key is None or len(key) != SESSION_MASTER_KEY_BYTES:
        _note_kms_resolution_failure()
        raise SessionCryptoError(
            f"SERVER_AES_MASTER_KEY via KMS must resolve to {SESSION_MASTER_KEY_BYTES} bytes"
        )
    return key


def _load_configured_key() -> Optional[bytes]:
    """解析 SERVER_AES_MASTER_KEY：KMS 密文形态委托 SecurityUtils，裸形态直接解码。"""
    raw = (read_raw_secret("SERVER_AES_MASTER_KEY") or "").strip()
    if not raw:
        return None
    if _kms_enabled():
        return _load_kms_root_key()
    try:
        key = base64.b64decode(raw, validate=True)
    except Exception as exc:
        raise SessionCryptoError(
            "SERVER_AES_MASTER_KEY must be valid base64"
        ) from exc
    if len(key) != SESSION_MASTER_KEY_BYTES:
        raise SessionCryptoError(
            f"SERVER_AES_MASTER_KEY must decode to {SESSION_MASTER_KEY_BYTES} bytes"
        )
    return key


def _read_key_file(path: Path) -> bytes:
    try:
        raw = path.read_text(encoding="ascii").strip()
    except OSError as exc:
        raise SessionCryptoError(
            f"cannot read session master key file {path}: {exc}"
        ) from exc
    try:
        key = base64.b64decode(raw, validate=True)
    except Exception as exc:
        raise SessionCryptoError(
            f"session master key file {path} is not valid base64"
        ) from exc
    if len(key) != SESSION_MASTER_KEY_BYTES:
        raise SessionCryptoError(
            f"session master key file {path} must decode to {SESSION_MASTER_KEY_BYTES} bytes"
        )
    return key


def _write_key_file(path: Path, key: bytes) -> None:
    # O_EXCL 保证多 worker 并发首次启动时只有一个进程真正创建文件。
    flags = os.O_WRONLY | os.O_CREAT | os.O_EXCL | getattr(os, "O_BINARY", 0)
    fd = os.open(str(path), flags, 0o600)
    try:
        os.write(fd, base64.b64encode(key))
    finally:
        os.close(fd)
    try:
        os.chmod(str(path), 0o600)
    except OSError as exc:
        logger.warning("session crypto: cannot enforce 0600 on %s: %s", path, exc)


def _load_or_create_file_key(path: Path) -> bytes:
    try:
        path.parent.mkdir(parents=True, exist_ok=True)
    except OSError as exc:
        raise SessionCryptoError(
            f"cannot create session master key directory {path.parent}: {exc}"
        ) from exc

    key = os.urandom(SESSION_MASTER_KEY_BYTES)
    try:
        _write_key_file(path, key)
        return key
    except FileExistsError:
        pass
    except OSError as exc:
        raise SessionCryptoError(
            f"cannot write session master key file {path}: {exc}"
        ) from exc

    # 另一个 worker 已创建文件；等待其写完再读取。
    deadline = time.monotonic() + _KEY_FILE_WAIT_SECONDS
    while True:
        try:
            return _read_key_file(path)
        except SessionCryptoError:
            if time.monotonic() >= deadline:
                raise
            time.sleep(0.01)


def ensure_session_master_key() -> bytes:
    """返回会话层主密钥；首次解析时加载或创建并缓存。

    缓存命中走无锁快路径（每个请求的加解密都会经过这里）。首次解析在
    ``_key_lock`` 外执行（双重检查锁定）：KMS 路径含 IAM/KMS 远程调用，单次
    故障可达数十秒，锁内执行会让故障期所有请求串行排队，把「登录 503」
    放大为会话层整体不可用；KMS 解析失败另以短 TTL 负缓存快速失败。
    """
    global _cached_key
    key = _cached_key
    if key is not None:
        return key
    if time.monotonic() < _kms_negative_cache_until:
        raise SessionCryptoError(
            f"session master key KMS resolution failed within "
            f"{_KMS_FAILURE_NEGATIVE_TTL_SECONDS:.0f}s (negative cache)"
        )
    # 锁外解析：KMS 网络故障期间不占用进程级 _key_lock。
    configured = _load_configured_key()
    with _key_lock:
        if _cached_key is not None:
            return _cached_key
        if configured is not None:
            _cached_key = configured
            return configured

        path = _key_file_path()
        key = _load_or_create_file_key(path)
        _cached_key = key
        logger.warning(
            "SERVER_AES_MASTER_KEY is not configured; using session-layer key file %s. "
            "Multi-host/multi-replica deployments MUST configure a shared "
            "SERVER_AES_MASTER_KEY instead of relying on a local key file.",
            path,
        )
        return key


def reset_session_crypto_cache() -> None:
    """清空进程内密钥缓存与负缓存（测试或密钥轮换时使用）。"""
    global _cached_key, _kms_negative_cache_until
    with _key_lock:
        _cached_key = None
        _kms_negative_cache_until = 0.0


def encrypt_session_value(plaintext: Optional[str]) -> Optional[str]:
    """加密会话层敏感值（第三方 token 等）；失败抛 :class:`SessionCryptoError`。"""
    if not plaintext:
        return None
    key = ensure_session_master_key()
    salt = os.urandom(_SALT_LEN)
    nonce = os.urandom(_NONCE_LEN)
    encryption_key = SecurityUtils.hkdf_drive(key, salt)
    encrypted = AESGCM(encryption_key).encrypt(nonce, plaintext.encode("utf-8"), None)
    ciphertext = encrypted[:-_TAG_LEN]
    auth_tag = encrypted[-_TAG_LEN:]
    result = base64.b64encode(salt + nonce + ciphertext + auth_tag).decode("utf-8")
    if result == plaintext:
        # 防御性检查：任何情况下都不能把明文当密文写库。
        raise SessionCryptoError("encrypted session value equals plaintext")
    return result


def decrypt_session_value(ciphertext: Optional[str]) -> Optional[str]:
    """解密会话层敏感值；无效密文抛 :class:`SessionCryptoError`。"""
    if not ciphertext:
        return None
    key = ensure_session_master_key()
    try:
        data = base64.b64decode(ciphertext, validate=True)
    except Exception as exc:
        raise SessionCryptoError("session value is not valid base64") from exc
    min_len = _SALT_LEN + _NONCE_LEN + _TAG_LEN
    if len(data) < min_len:
        raise SessionCryptoError("session value ciphertext is too short")

    salt = data[:_SALT_LEN]
    nonce = data[_SALT_LEN:_SALT_LEN + _NONCE_LEN]
    body = data[_SALT_LEN + _NONCE_LEN:-_TAG_LEN]
    auth_tag = data[-_TAG_LEN:]
    encryption_key = SecurityUtils.hkdf_drive(key, salt)
    try:
        plaintext = AESGCM(encryption_key).decrypt(nonce, body + auth_tag, None)
    except Exception as exc:
        raise SessionCryptoError("session value decryption failed") from exc
    return plaintext.decode("utf-8")
