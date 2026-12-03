# Copyright (c) Huawei Technologies Co., Ltd. 2026. All rights reserved.

"""Playground session auth must fail closed when the session record is missing."""

from __future__ import annotations

import asyncio
import os
from types import SimpleNamespace
from unittest.mock import AsyncMock, MagicMock

os.environ.setdefault("STORE_DB_URL", "mysql+pymysql://test:test@127.0.0.1:3306/test")

from fastapi import FastAPI
from fastapi.responses import Response
from fastapi.testclient import TestClient

from plugins_market.core.auth import AuthContext, require_auth
from plugins_market.core.config import settings
from plugins_market.core.playground_state import (
    MemoryPlaygroundStateStore,
    PlaygroundSessionRecord,
    RedisPlaygroundStateStore,
)
from plugins_market.routers import playground_proxy as proxy


def _patch_store(monkeypatch, record):
    store = SimpleNamespace(
        get_session=AsyncMock(return_value=record),
        release_session=AsyncMock(),
        touch_session=AsyncMock(),
        allow_message=AsyncMock(return_value=True),
    )
    monkeypatch.setattr(proxy, "get_playground_state_store", lambda: store)
    return store


def _patch_forward(monkeypatch):
    calls: list[str] = []

    async def fake_forward(request, target, body, extra_headers=None, *, stream=False):
        calls.append(target)
        return Response(content=b"ok", status_code=200)

    monkeypatch.setattr(proxy, "forward_to_runner", fake_forward)
    return calls


def _client(auth: AuthContext | None = None) -> TestClient:
    app = FastAPI()
    if auth is not None:
        def _auth_override() -> AuthContext:
            return auth
        app.dependency_overrides[require_auth] = _auth_override
    app.include_router(proxy.router, prefix="/api/v1")
    return TestClient(app)


def _detail_error(resp) -> str:
    payload = resp.json().get("detail") or {}
    if isinstance(payload, dict):
        return str(payload.get("error") or "")
    return ""


def test_check_session_token_denies_missing_record(monkeypatch):
    store = _patch_store(monkeypatch, None)
    calls = _patch_forward(monkeypatch)
    with _client() as client:
        resp = client.post(
            "/api/v1/playground/sessions/sid-missing/beacon",
            params={"pt": "secret"},
        )
    assert resp.status_code == 403
    assert _detail_error(resp) == "invalid_session_token"
    assert calls == []
    store.touch_session.assert_not_awaited()


def test_check_session_token_denies_empty_token(monkeypatch):
    store = _patch_store(monkeypatch, PlaygroundSessionRecord(user_id="u1", token=""))
    calls = _patch_forward(monkeypatch)
    with _client() as client:
        resp = client.post(
            "/api/v1/playground/sessions/sid-empty/beacon",
            params={"pt": "secret"},
        )
    assert resp.status_code == 403
    assert _detail_error(resp) == "invalid_session_token"
    assert calls == []
    store.touch_session.assert_not_awaited()


def test_check_session_token_accepts_matching_token(monkeypatch):
    store = _patch_store(
        monkeypatch, PlaygroundSessionRecord(user_id="u1", token="secret")
    )
    calls = _patch_forward(monkeypatch)
    with _client() as client:
        ok = client.post(
            "/api/v1/playground/sessions/sid-ok/beacon",
            params={"pt": "secret"},
        )
        bad = client.post(
            "/api/v1/playground/sessions/sid-ok/beacon",
            params={"pt": "wrong"},
        )
    assert ok.status_code == 200
    assert bad.status_code == 403
    assert _detail_error(bad) == "invalid_session_token"
    assert len(calls) == 1
    store.touch_session.assert_awaited_once_with(
        "sid-ok", settings.playground_session_ttl_seconds
    )


def test_check_session_token_missing_or_wrong_does_not_touch(monkeypatch):
    store = _patch_store(monkeypatch, None)
    _patch_forward(monkeypatch)
    with _client() as client:
        client.post(
            "/api/v1/playground/sessions/sid-missing/beacon",
            params={"pt": "secret"},
        )
        client.get(
            "/api/v1/playground/sessions/sid-missing/stream",
            params={"pt": "secret"},
        )
    store.touch_session.assert_not_awaited()

    store = _patch_store(
        monkeypatch, PlaygroundSessionRecord(user_id="u1", token="secret")
    )
    _patch_forward(monkeypatch)
    with _client() as client:
        client.post(
            "/api/v1/playground/sessions/sid-ok/beacon",
            params={"pt": "forged"},
        )
    store.touch_session.assert_not_awaited()


def test_ensure_session_owner_404_when_missing(monkeypatch):
    store = _patch_store(monkeypatch, None)
    calls = _patch_forward(monkeypatch)
    auth = AuthContext(is_admin=False, acting_user_id="u1")
    with _client(auth) as client:
        resp = client.post(
            "/api/v1/playground/sessions/sid-missing/messages",
            json={"text": "hi"},
        )
        stream = client.get(
            "/api/v1/playground/sessions/sid-missing/stream",
            params={"pt": "secret"},
        )
        beacon = client.post(
            "/api/v1/playground/sessions/sid-missing/beacon",
            params={"pt": "secret"},
        )
    assert resp.status_code == 404
    assert _detail_error(resp) == "session_not_found"
    assert stream.status_code == 403
    assert _detail_error(stream) == "invalid_session_token"
    assert beacon.status_code == 403
    assert _detail_error(beacon) == "invalid_session_token"
    assert calls == []
    store.touch_session.assert_not_awaited()


def test_delete_session_forwards_when_record_missing(monkeypatch):
    store = _patch_store(monkeypatch, None)
    calls = _patch_forward(monkeypatch)
    auth = AuthContext(is_admin=False, acting_user_id="u1")
    with _client(auth) as client:
        deleted = client.delete("/api/v1/playground/sessions/sid-missing")
        msg = client.post(
            "/api/v1/playground/sessions/sid-missing/messages",
            json={"text": "hi"},
        )
        stream = client.get(
            "/api/v1/playground/sessions/sid-missing/stream",
            params={"pt": "secret"},
        )
        beacon = client.post(
            "/api/v1/playground/sessions/sid-missing/beacon",
            params={"pt": "secret"},
        )
    assert deleted.status_code == 200
    assert len(calls) == 1
    assert "sessions/sid-missing" in calls[0]
    assert "/messages" not in calls[0]
    assert msg.status_code == 404
    assert _detail_error(msg) == "session_not_found"
    assert stream.status_code == 403
    assert beacon.status_code == 403
    store.touch_session.assert_not_awaited()
    store.release_session.assert_awaited()


def test_ensure_session_owner_403_when_orphaned(monkeypatch):
    store = _patch_store(
        monkeypatch, PlaygroundSessionRecord(user_id="", token="secret")
    )
    calls = _patch_forward(monkeypatch)
    auth = AuthContext(is_admin=False, acting_user_id="u1")
    with _client(auth) as client:
        resp = client.delete("/api/v1/playground/sessions/sid-orphan")
    assert resp.status_code == 403
    assert _detail_error(resp) == "session_orphaned"
    assert calls == []
    store.touch_session.assert_not_awaited()


def test_ensure_session_owner_403_when_not_owner(monkeypatch):
    store = _patch_store(
        monkeypatch, PlaygroundSessionRecord(user_id="other", token="secret")
    )
    calls = _patch_forward(monkeypatch)
    auth = AuthContext(is_admin=False, acting_user_id="u1")
    with _client(auth) as client:
        resp = client.delete("/api/v1/playground/sessions/sid-other")
    assert resp.status_code == 403
    assert _detail_error(resp) == "not_your_session"
    assert calls == []
    store.touch_session.assert_not_awaited()


def test_ensure_session_owner_allows_owner(monkeypatch):
    store = _patch_store(
        monkeypatch, PlaygroundSessionRecord(user_id="u1", token="secret")
    )
    calls = _patch_forward(monkeypatch)
    auth = AuthContext(is_admin=False, acting_user_id="u1")
    with _client(auth) as client:
        resp = client.delete("/api/v1/playground/sessions/sid-mine")
    assert resp.status_code == 200
    assert calls
    store.touch_session.assert_awaited_once_with(
        "sid-mine", settings.playground_session_ttl_seconds
    )


def test_ensure_session_owner_admin_bypasses_missing_record(monkeypatch):
    store = _patch_store(monkeypatch, None)
    calls = _patch_forward(monkeypatch)
    auth = AuthContext(is_admin=True, acting_user_id="admin")
    with _client(auth) as client:
        resp = client.delete("/api/v1/playground/sessions/sid-missing")
    assert resp.status_code == 200
    assert calls
    store.touch_session.assert_not_awaited()


def test_memory_touch_session_is_noop():
    store = MemoryPlaygroundStateStore()
    rec = PlaygroundSessionRecord(user_id="u1", token="t", runner_addr="url")

    async def run():
        await store.register_session("s", rec, 60)
        await store.touch_session("s", 60)
        await store.touch_session("missing", 60)
        return await store.get_session("s")

    assert asyncio.run(run()) == rec


def test_redis_touch_session_expires_existing_keys_only(monkeypatch):
    client = MagicMock()
    pipe = client.pipeline.return_value
    pipe.execute = AsyncMock()
    client.hgetall = AsyncMock(
        side_effect=[
            {"user_id": "u", "token": "t", "runner": "url"},
            {},
        ]
    )
    monkeypatch.setattr("redis.asyncio.Redis", MagicMock(return_value=client))
    store = RedisPlaygroundStateStore(host="redis.test", port=6379, db=0, password="")

    async def run():
        await store.touch_session("s", 7200)
        await store.touch_session("gone", 7200)

    asyncio.run(run())
    assert pipe.expire.call_count == 2
    pipe.expire.assert_any_call("pg:sess:s", 7200)
    pipe.expire.assert_any_call("pg:usess:u", 7200)
    assert client.hgetall.await_count == 2
