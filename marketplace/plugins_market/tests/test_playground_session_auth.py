# Copyright (c) Huawei Technologies Co., Ltd. 2026. All rights reserved.

"""Playground session auth must fail closed when the session record is missing."""

from __future__ import annotations

import asyncio
import os
from types import SimpleNamespace
from unittest.mock import AsyncMock

os.environ.setdefault("STORE_DB_URL", "mysql+pymysql://test:test@127.0.0.1:3306/test")

import pytest
from fastapi import HTTPException
from starlette.requests import Request

from plugins_market.core.auth import AuthContext
from plugins_market.core.playground_state import PlaygroundSessionRecord
from plugins_market.routers import playground_proxy as proxy


def _request(query: str = "") -> Request:
    return Request(
        {
            "type": "http",
            "asgi": {"version": "3.0"},
            "http_version": "1.1",
            "method": "GET",
            "scheme": "http",
            "path": "/",
            "raw_path": b"/",
            "query_string": query.encode("ascii"),
            "headers": [],
            "client": ("127.0.0.1", 1234),
            "server": ("test", 80),
        }
    )


def _patch_store(monkeypatch, record):
    store = SimpleNamespace(get_session=AsyncMock(return_value=record))
    monkeypatch.setattr(proxy, "_store", lambda: store)
    return store


def test_check_session_token_denies_missing_record(monkeypatch):
    _patch_store(monkeypatch, None)

    async def _run():
        return await proxy._check_session_token("sid-missing", _request("pt=secret"))

    assert asyncio.run(_run()) is False


def test_check_session_token_denies_empty_token(monkeypatch):
    _patch_store(monkeypatch, PlaygroundSessionRecord(user_id="u1", token=""))

    async def _run():
        return await proxy._check_session_token("sid-empty", _request("pt=secret"))

    assert asyncio.run(_run()) is False


def test_check_session_token_accepts_matching_token(monkeypatch):
    _patch_store(monkeypatch, PlaygroundSessionRecord(user_id="u1", token="secret"))

    async def _run():
        ok = await proxy._check_session_token("sid-ok", _request("pt=secret"))
        bad = await proxy._check_session_token("sid-ok", _request("pt=wrong"))
        return ok, bad

    ok, bad = asyncio.run(_run())
    assert ok is True
    assert bad is False


def test_ensure_session_owner_404_when_missing(monkeypatch):
    _patch_store(monkeypatch, None)
    auth = AuthContext(is_admin=False, acting_user_id="u1")

    async def _run():
        await proxy._ensure_session_owner("sid-missing", auth)

    with pytest.raises(HTTPException) as exc:
        asyncio.run(_run())
    assert exc.value.status_code == 404
    assert exc.value.detail["error"] == "session_not_found"


def test_ensure_session_owner_403_when_orphaned(monkeypatch):
    _patch_store(monkeypatch, PlaygroundSessionRecord(user_id="", token="secret"))
    auth = AuthContext(is_admin=False, acting_user_id="u1")

    async def _run():
        await proxy._ensure_session_owner("sid-orphan", auth)

    with pytest.raises(HTTPException) as exc:
        asyncio.run(_run())
    assert exc.value.status_code == 403
    assert exc.value.detail["error"] == "session_orphaned"


def test_ensure_session_owner_403_when_not_owner(monkeypatch):
    _patch_store(monkeypatch, PlaygroundSessionRecord(user_id="other", token="secret"))
    auth = AuthContext(is_admin=False, acting_user_id="u1")

    async def _run():
        await proxy._ensure_session_owner("sid-other", auth)

    with pytest.raises(HTTPException) as exc:
        asyncio.run(_run())
    assert exc.value.status_code == 403
    assert exc.value.detail["error"] == "not_your_session"


def test_ensure_session_owner_allows_owner(monkeypatch):
    _patch_store(monkeypatch, PlaygroundSessionRecord(user_id="u1", token="secret"))
    auth = AuthContext(is_admin=False, acting_user_id="u1")

    async def _run():
        await proxy._ensure_session_owner("sid-mine", auth)

    asyncio.run(_run())


def test_ensure_session_owner_admin_bypasses_missing_record(monkeypatch):
    _patch_store(monkeypatch, None)
    auth = AuthContext(is_admin=True, acting_user_id="admin")

    async def _run():
        await proxy._ensure_session_owner("sid-missing", auth)

    asyncio.run(_run())
