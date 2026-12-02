# Copyright (c) Huawei Technologies Co., Ltd. 2026. All rights reserved.

"""Playground session auth must fail closed when the session record is missing."""

from __future__ import annotations

import os
from types import SimpleNamespace
from unittest.mock import AsyncMock

os.environ.setdefault("STORE_DB_URL", "mysql+pymysql://test:test@127.0.0.1:3306/test")

from fastapi import FastAPI
from fastapi.responses import Response
from fastapi.testclient import TestClient

from plugins_market.core.auth import AuthContext, require_auth
from plugins_market.core.playground_state import PlaygroundSessionRecord
from plugins_market.routers import playground_proxy as proxy


def _patch_store(monkeypatch, record):
    store = SimpleNamespace(
        get_session=AsyncMock(return_value=record),
        release_session=AsyncMock(),
    )
    monkeypatch.setattr(proxy, "_store", lambda: store)
    return store


def _patch_forward(monkeypatch):
    calls: list[str] = []

    async def fake_forward(request, target, body, extra_headers=None, *, stream=False):
        calls.append(target)
        return Response(content=b"ok", status_code=200)

    monkeypatch.setattr(proxy, "_forward", fake_forward)
    return calls


def _client(auth: AuthContext | None = None) -> TestClient:
    app = FastAPI()
    if auth is not None:
        app.dependency_overrides[require_auth] = lambda: auth
    app.include_router(proxy.router, prefix="/api/v1")
    return TestClient(app)


def _detail_error(resp) -> str:
    payload = resp.json().get("detail") or {}
    if isinstance(payload, dict):
        return str(payload.get("error") or "")
    return ""


def test_check_session_token_denies_missing_record(monkeypatch):
    _patch_store(monkeypatch, None)
    calls = _patch_forward(monkeypatch)
    with _client() as client:
        resp = client.post(
            "/api/v1/playground/sessions/sid-missing/beacon",
            params={"pt": "secret"},
        )
    assert resp.status_code == 403
    assert _detail_error(resp) == "invalid_session_token"
    assert calls == []


def test_check_session_token_denies_empty_token(monkeypatch):
    _patch_store(monkeypatch, PlaygroundSessionRecord(user_id="u1", token=""))
    calls = _patch_forward(monkeypatch)
    with _client() as client:
        resp = client.post(
            "/api/v1/playground/sessions/sid-empty/beacon",
            params={"pt": "secret"},
        )
    assert resp.status_code == 403
    assert _detail_error(resp) == "invalid_session_token"
    assert calls == []


def test_check_session_token_accepts_matching_token(monkeypatch):
    _patch_store(monkeypatch, PlaygroundSessionRecord(user_id="u1", token="secret"))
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


def test_ensure_session_owner_404_when_missing(monkeypatch):
    _patch_store(monkeypatch, None)
    calls = _patch_forward(monkeypatch)
    auth = AuthContext(is_admin=False, acting_user_id="u1")
    with _client(auth) as client:
        resp = client.delete("/api/v1/playground/sessions/sid-missing")
    assert resp.status_code == 404
    assert _detail_error(resp) == "session_not_found"
    assert calls == []


def test_ensure_session_owner_403_when_orphaned(monkeypatch):
    _patch_store(monkeypatch, PlaygroundSessionRecord(user_id="", token="secret"))
    calls = _patch_forward(monkeypatch)
    auth = AuthContext(is_admin=False, acting_user_id="u1")
    with _client(auth) as client:
        resp = client.delete("/api/v1/playground/sessions/sid-orphan")
    assert resp.status_code == 403
    assert _detail_error(resp) == "session_orphaned"
    assert calls == []


def test_ensure_session_owner_403_when_not_owner(monkeypatch):
    _patch_store(monkeypatch, PlaygroundSessionRecord(user_id="other", token="secret"))
    calls = _patch_forward(monkeypatch)
    auth = AuthContext(is_admin=False, acting_user_id="u1")
    with _client(auth) as client:
        resp = client.delete("/api/v1/playground/sessions/sid-other")
    assert resp.status_code == 403
    assert _detail_error(resp) == "not_your_session"
    assert calls == []


def test_ensure_session_owner_allows_owner(monkeypatch):
    _patch_store(monkeypatch, PlaygroundSessionRecord(user_id="u1", token="secret"))
    calls = _patch_forward(monkeypatch)
    auth = AuthContext(is_admin=False, acting_user_id="u1")
    with _client(auth) as client:
        resp = client.delete("/api/v1/playground/sessions/sid-mine")
    assert resp.status_code == 200
    assert calls


def test_ensure_session_owner_admin_bypasses_missing_record(monkeypatch):
    _patch_store(monkeypatch, None)
    calls = _patch_forward(monkeypatch)
    auth = AuthContext(is_admin=True, acting_user_id="admin")
    with _client(auth) as client:
        resp = client.delete("/api/v1/playground/sessions/sid-missing")
    assert resp.status_code == 200
    assert calls
