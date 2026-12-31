# Copyright (c) Huawei Technologies Co., Ltd. 2026. All rights reserved.

"""Playground create_session must fail closed when a liveness probe errors (#285).

Probe exceptions mean the runner state is unknown, not that every active
session is dead.  Releasing sessions on an exception wipes the concurrency
accounting and lets callers bypass ``playground_max_concurrent_sessions``.
"""

# pylint: disable=protected-access

from __future__ import annotations

import asyncio
import json
from unittest.mock import AsyncMock, patch

import pytest
from fastapi import HTTPException, Request
from starlette.responses import Response

from plugins_market.core.auth import AuthContext
from plugins_market.core.playground_state import (
    MemoryPlaygroundStateStore,
    PlaygroundSessionRecord,
)
from plugins_market.routers import playground_proxy


def _run(coro):
    return asyncio.run(coro)


def _request(path: str = "/api/v1/playground/sessions", body: bytes = b"{}") -> Request:
    sent = False

    async def receive():
        nonlocal sent
        if sent:
            return {"type": "http.disconnect"}
        sent = True
        return {"type": "http.request", "body": body, "more_body": False}

    return Request({
        "type": "http",
        "method": "POST",
        "path": path,
        "query_string": b"",
        "headers": [],
    }, receive=receive)


def _seed_store(session_ids: tuple[str, ...]) -> MemoryPlaygroundStateStore:
    store = MemoryPlaygroundStateStore()

    async def seed() -> None:
        for sid in session_ids:
            await store.register_session(
                sid, PlaygroundSessionRecord("user-a", token=f"cap-{sid}"), 3600,
            )

    _run(seed())
    return store


async def _identity_inject(body: bytes) -> bytes:
    return body


@pytest.mark.parametrize(
    "failure",
    [
        HTTPException(status_code=503, detail={"error": "skill_runner_unavailable"}),
        RuntimeError("probe failed"),
    ],
)
def test_probe_error_keeps_all_active_sessions_and_returns_503(failure: Exception) -> None:
    store = _seed_store(("session-a", "session-b"))
    forward = AsyncMock(side_effect=AssertionError("must not create a session"))

    async def probe(sid: str) -> bool:
        if sid == "session-a":
            raise failure
        return True

    auth = AuthContext(is_admin=False, acting_user_id="user-a")
    with (
        patch.object(playground_proxy, "_store", return_value=store),
        patch.object(playground_proxy, "_session_still_alive", probe),
        patch.object(playground_proxy, "_inject_skill_content", _identity_inject),
        patch.object(playground_proxy, "_forward", forward),
        patch.object(playground_proxy.settings, "playground_max_concurrent_sessions", 1),
        patch.object(playground_proxy.settings, "playground_daily_limit", 0),
    ):
        with pytest.raises(HTTPException) as raised:
            _run(playground_proxy.create_session(_request(), auth, db=None))

    assert raised.value.status_code == 503
    assert raised.value.detail["error"] == "skill_runner_unavailable"
    assert set(_run(store.list_user_sessions("user-a"))) == {"session-a", "session-b"}
    forward.assert_not_awaited()


def test_liveness_probe_treats_missing_and_ownerless_records_as_dead() -> None:
    store = MemoryPlaygroundStateStore()
    _run(store.register_session("session-orphan", PlaygroundSessionRecord("", token=""), 3600))
    with patch.object(playground_proxy, "_store", return_value=store):
        assert _run(playground_proxy._session_still_alive("session-missing")) is False
        assert _run(playground_proxy._session_still_alive("session-orphan")) is False


def test_stale_listed_session_is_released_and_create_continues() -> None:
    class _StaleListStore(MemoryPlaygroundStateStore):
        def __init__(self) -> None:
            super().__init__()
            self._first_list = True

        async def list_user_sessions(self, user_id: str) -> list[str]:
            actual = await super().list_user_sessions(user_id)
            if self._first_list:
                self._first_list = False
                return sorted(set(actual) | {"session-lost"})
            return actual

    store = _StaleListStore()

    async def forward(request, target, body, extra_headers=None, **kwargs):
        return Response(
            content=json.dumps({"session_id": "session-new"}),
            status_code=200,
            media_type="application/json",
        )

    auth = AuthContext(is_admin=False, acting_user_id="user-a")
    with (
        patch.object(playground_proxy, "_store", return_value=store),
        patch.object(playground_proxy, "_inject_skill_content", _identity_inject),
        patch.object(playground_proxy, "_forward", forward),
        patch.object(playground_proxy.settings, "playground_max_concurrent_sessions", 5),
        patch.object(playground_proxy.settings, "playground_daily_limit", 0),
    ):
        response = _run(playground_proxy.create_session(_request(), auth, db=None))

    assert response.status_code == 200
    assert set(_run(store.list_user_sessions("user-a"))) == {"session-new"}
    assert _run(store.get_session("session-lost")) is None


def test_only_explicitly_dead_sessions_are_released_and_create_continues() -> None:
    store = _seed_store(("session-dead", "session-alive"))
    captured = {}

    async def probe(sid: str) -> bool:
        return sid != "session-dead"

    async def forward(request, target, body, extra_headers=None, **kwargs):
        captured["target"] = target
        return Response(
            content=json.dumps({"session_id": "session-new", "instance_addr": "http://runner-b"}),
            status_code=200,
            media_type="application/json",
        )

    auth = AuthContext(is_admin=False, acting_user_id="user-a")
    with (
        patch.object(playground_proxy, "_store", return_value=store),
        patch.object(playground_proxy, "_session_still_alive", probe),
        patch.object(playground_proxy, "_inject_skill_content", _identity_inject),
        patch.object(playground_proxy, "_forward", forward),
        patch.object(playground_proxy.settings, "playground_max_concurrent_sessions", 5),
        patch.object(playground_proxy.settings, "playground_daily_limit", 0),
    ):
        response = _run(playground_proxy.create_session(_request(), auth, db=None))

    assert response.status_code == 200
    assert captured["target"].endswith("/api/v1/playground/sessions")
    assert set(_run(store.list_user_sessions("user-a"))) == {"session-alive", "session-new"}
    assert _run(store.get_session("session-dead")) is None
    assert _run(store.get_session("session-alive")) is not None
    assert _run(store.get_session("session-new")) is not None
