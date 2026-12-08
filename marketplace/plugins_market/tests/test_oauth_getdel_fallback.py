# Copyright (c) Huawei Technologies Co., Ltd. 2026. All rights reserved.

"""Redis <6.2 get_del fallback must be atomic and must not swallow real errors."""

from __future__ import annotations

import os
import threading

os.environ.setdefault("STORE_DB_URL", "mysql+pymysql://test:test@127.0.0.1:3306/test")

import pytest
from redis.exceptions import ConnectionError as RedisConnectionError
from redis.exceptions import ResponseError

from plugins_market.core.oauth_session_store import _GETDEL_LUA, _RedisOAuthStore


class _AtomicLuaClient:
    """Stand-in for Redis <6.2: no GETDEL, EVAL is serialized."""

    def __init__(self) -> None:
        self.data: dict[str, str] = {}
        self.lock = threading.Lock()
        self.eval_calls = 0

    @staticmethod
    def ping() -> bool:
        return True

    @staticmethod
    def getdel(key: str) -> str | None:
        raise AttributeError("GETDEL")

    def setex(self, key: str, ttl: int, value: str) -> None:
        self.data[key] = value

    def eval(self, script: str, numkeys: int, *keys_and_args: str) -> str | None:
        assert script == _GETDEL_LUA
        assert numkeys == 1
        key = keys_and_args[0]
        with self.lock:
            self.eval_calls += 1
            value = self.data.pop(key, None)
            return value


def _store_with_client(monkeypatch, client) -> _RedisOAuthStore:
    monkeypatch.setattr(
        "plugins_market.core.oauth_session_store.create_redis_client",
        lambda **kwargs: client,
    )
    return _RedisOAuthStore(host="127.0.0.1", port=6379, db=0, password="")


def test_lua_fallback_returns_value_once(monkeypatch) -> None:
    client = _AtomicLuaClient()
    store = _store_with_client(monkeypatch, client)
    store.set_ex("k", "once", 60)
    assert store.get_del("k") == "once"
    assert store.get_del("k") is None
    assert client.eval_calls == 2


def test_lua_fallback_is_atomic_under_concurrency(monkeypatch) -> None:
    client = _AtomicLuaClient()
    store = _store_with_client(monkeypatch, client)
    store.set_ex("k", "token", 60)
    results: list[str | None] = [None, None]

    def redeem(index: int) -> None:
        results[index] = store.get_del("k")

    threads = [threading.Thread(target=redeem, args=(i,)) for i in range(2)]
    for t in threads:
        t.start()
    for t in threads:
        t.join()
    assert results.count("token") == 1
    assert results.count(None) == 1
    assert "k" not in client.data


def test_response_error_falls_back_to_lua(monkeypatch) -> None:
    class Client:
        @staticmethod
        def ping() -> bool:
            return True

        @staticmethod
        def getdel(key: str) -> str | None:
            raise ResponseError("unknown command `GETDEL`")

        @staticmethod
        def eval(script: str, numkeys: int, *keys_and_args: str) -> str:
            return "v"

        @staticmethod
        def pipeline():
            raise AssertionError("pipeline must not be used")

    assert _store_with_client(monkeypatch, Client()).get_del("k") == "v"


def test_connection_error_is_not_swallowed(monkeypatch) -> None:
    class Client:
        @staticmethod
        def ping() -> bool:
            return True

        @staticmethod
        def getdel(key: str) -> str | None:
            raise RedisConnectionError("redis down")

        @staticmethod
        def eval(script: str, numkeys: int, *keys_and_args: str) -> str:
            raise AssertionError("must not fall back")

        @staticmethod
        def pipeline():
            raise AssertionError("must not fall back")

    with pytest.raises(RedisConnectionError):
        _store_with_client(monkeypatch, Client()).get_del("k")
