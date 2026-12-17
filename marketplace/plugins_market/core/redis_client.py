# Copyright (c) Huawei Technologies Co., Ltd. 2026. All rights reserved.

"""Shared Redis / DCS connection kwargs from marketplace Settings."""

from __future__ import annotations

import threading
from typing import Any

from common.redis_client import create_redis_client as _create_redis_client
from common.security.security_utils import SecurityUtils
from plugins_market.core.config import settings


def resolve_redis_ssl() -> bool:
    """
    SSL for Redis clients.

    - Explicit MARKET_REDIS_SSL / REDIS_SSL wins when set.
    - Else CACHE_BACKEND=dcs (or REDIS_BACKEND=dcs) defaults to True (Huawei DCS).
    - Else False (local Redis / docker).
    """
    raw = (settings.redis_ssl_env or "").strip().lower()
    if raw in {"1", "true", "yes", "on"}:
        return True
    if raw in {"0", "false", "no", "off"}:
        return False
    backend = (settings.cache_backend or "redis").strip().lower()
    return backend in {"dcs", "huawei_dcs", "huaweicloud_dcs"}


def redis_connection_kwargs(*, decode_responses: bool = True) -> dict[str, Any]:
    """Build kwargs for redis.Redis / redis.asyncio.Redis."""
    host = (settings.redis_host or "").strip()
    username = (settings.redis_username or "").strip()
    password = (SecurityUtils.get_decrypt_secret("MARKET_REDIS_PASSWORD", default="") or "").strip()
    kwargs: dict[str, Any] = {
        "host": host,
        "port": int(settings.redis_port),
        "db": int(settings.redis_db),
        "decode_responses": decode_responses,
        "socket_connect_timeout": 2.0,
        "socket_timeout": 2.0,
        "health_check_interval": 30,
    }
    if username:
        kwargs["username"] = username
    if password:
        kwargs["password"] = password
    if resolve_redis_ssl():
        kwargs["ssl"] = True
    return kwargs


def create_redis_client(*, decode_responses: bool = True, **overrides):
    """Create the shared namespace-aware client, preserving per-use timeouts."""
    kwargs = redis_connection_kwargs(decode_responses=decode_responses)
    kwargs.update(overrides)
    return _create_redis_client(key_prefix=settings.redis_key_prefix, **kwargs)


_shared_client: Any = None
_shared_attempted = False
_shared_lock = threading.Lock()


def get_shared_redis_client():
    """懒加载共享客户端（decode_responses=True），供业务层入队/缓存等轻量读写。

    加锁防并发初始化竞态（多线程 FastAPI 同步路由并发首调）；
    首次失败后不再重试（_shared_attempted 置位，失败连接显式关闭防泄漏），
    返回 None 由调用方走降级路径——与 main.py 启动期连接互不影响；
    连接参数同 create_redis_client。
    """
    global _shared_client, _shared_attempted
    if _shared_client is not None:
        return _shared_client
    with _shared_lock:
        if _shared_client is not None:  # 双检:等锁期间他人已初始化
            return _shared_client
        if _shared_attempted:
            return None
        _shared_attempted = True
        if not (settings.redis_host or "").strip():
            return None
        client = None
        try:
            client = create_redis_client(decode_responses=True)
            client.ping()
            _shared_client = client
        except Exception as exc:  # noqa: BLE001
            from plugins_market.core.logging import get_logger

            get_logger(__name__).warning("shared redis client init failed: %s", exc)
            if client is not None:
                try:
                    client.close()
                except Exception:  # noqa: BLE001
                    pass
        return _shared_client
