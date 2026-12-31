# Copyright (c) Huawei Technologies Co., Ltd. 2026. All rights reserved.

"""Catch-all playground proxy must reject ambiguous path forms (#286).

Leading slashes, repeated separators, backslashes and dot segments are
normalized differently by Starlette, httpx and the runner.  Forwarding them
from the catch-all route lets callers bypass the dedicated authenticated
routes (auth/quota checks) while still reaching the same runner endpoint.
"""

# pylint: disable=protected-access

from __future__ import annotations

import asyncio
from unittest.mock import AsyncMock, patch

import pytest
from fastapi import FastAPI, HTTPException, Request
from fastapi.testclient import TestClient
from starlette.responses import Response

from plugins_market.core.playground_state import (
    MemoryPlaygroundStateStore,
    PlaygroundSessionRecord,
)
from plugins_market.routers import playground_proxy


def _run(coro):
    return asyncio.run(coro)


def _request(path: str, body: bytes = b"") -> Request:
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
        "query_string": path.partition("?")[2].encode(),
        "headers": [],
    }, receive=receive)


@pytest.mark.parametrize(
    "path",
    [
        "/sessions",
        "sessions//s1",
        "x/../sessions",
        "./sessions",
        "sessions/./s1",
        "sessions/../sessions",
        "sessions\\..\\sessions",
        "sessions\\s1",
        "sessions/s1\x00/stream",
    ],
)
def test_catch_all_rejects_ambiguous_paths_before_forwarding(path: str) -> None:
    forward = AsyncMock(side_effect=AssertionError("invalid path must not be forwarded"))
    with patch.object(playground_proxy, "_forward", forward):
        with pytest.raises(HTTPException) as raised:
            _run(playground_proxy.playground_proxy(path, _request(f"/api/v1/playground/{path}", b"{}")))
    assert raised.value.status_code == 400
    assert raised.value.detail["error"] == "invalid_proxy_path"
    forward.assert_not_awaited()


def test_router_rejects_double_slash_and_percent_encoded_traversal() -> None:
    app = FastAPI()
    app.include_router(playground_proxy.router, prefix="/api/v1")
    client = TestClient(app)
    for path in (
        "/api/v1/playground//sessions",
        "/api/v1/playground/x/%2e%2e/sessions",
        "/api/v1/playground/sessions%2f%2fs1",
    ):
        response = client.post(path, json={})
        assert response.status_code == 400
        assert response.json()["detail"]["error"] == "invalid_proxy_path"


def test_valid_session_path_still_uses_capability_token_and_owner() -> None:
    store = MemoryPlaygroundStateStore()
    _run(store.register_session(
        "session-a", PlaygroundSessionRecord("user-a", token="capability"), 3600,
    ))
    captured = {}

    async def forward(request, target, body, extra_headers=None, **kwargs):
        captured["target"] = target
        captured["headers"] = extra_headers
        return Response(status_code=204)

    with (
        patch.object(playground_proxy, "_store", return_value=store),
        patch.object(playground_proxy, "_forward", forward),
    ):
        response = _run(playground_proxy.playground_proxy(
            "sessions/session-a/stream",
            _request("/api/v1/playground/sessions/session-a/stream?pt=capability"),
        ))
    assert response.status_code == 204
    assert captured["target"].endswith("/api/v1/playground/sessions/session-a/stream")
    assert captured["headers"] == {"marketplace-user-id": "user-a"}
