# Copyright (c) Huawei Technologies Co., Ltd. 2026. All rights reserved.

"""Playground proxy authentication, identity and moderation regression tests."""
# 用例直接驱动代理内部函数（_forward/_strip_client_content/_check_session_token）：
# 这些函数没有对外入口，走完整路由需要真实 skill-runner 与存储依赖。
# pylint: disable=protected-access

from __future__ import annotations

import asyncio
from unittest.mock import AsyncMock, patch

import httpx
import pytest
from fastapi import HTTPException, Request

from plugins_market.core.auth import AuthContext
from plugins_market.core.playground_state import (
    MemoryPlaygroundStateStore,
    PlaygroundSessionRecord,
)
from plugins_market.routers import playground_proxy


def _run(coro):
    return asyncio.run(coro)


def _request(path: str, headers: dict[str, str] | None = None) -> Request:
    return Request({
        "type": "http",
        "method": "GET",
        "path": path,
        "query_string": path.partition("?")[2].encode(),
        "headers": [(k.lower().encode(), v.encode()) for k, v in (headers or {}).items()],
    }, receive=AsyncMock(return_value={"type": "http.request", "body": b"", "more_body": False}))


def test_proxy_forwards_service_credential_and_strips_browser_identity() -> None:
    captured = {}

    async def handler(request: httpx.Request, **kwargs) -> httpx.Response:
        captured.update(request.headers)
        return httpx.Response(200, json={"status": "ok"})

    request = _request("/api/v1/playground/sessions/s/stream?pt=private", {
        "authorization": "Bearer browser-token",
        "x-system-token": "browser-system-token",
        "marketplace-user-id": "attacker",
    })
    with (
        patch.object(playground_proxy.settings, "skill_runner_control_api_token", "runner-secret"),
        patch.object(httpx.AsyncClient, "send", AsyncMock(side_effect=handler)),
    ):
        response = _run(playground_proxy._forward(
            request, "http://runner/api/v1/playground/sessions/s/stream", b"",
            extra_headers={"marketplace-user-id": "real-user"},
        ))
        assert response.status_code == 200

    assert captured["authorization"] == "Bearer runner-secret"
    assert captured["marketplace-user-id"] == "real-user"
    assert "x-system-token" not in captured


def test_non_admin_execution_content_is_stripped_before_approved_injection() -> None:
    payload = (
        b'{"skill_id":"approved-skill","skill_md":"attacker",'
        b'"system_prompt":"attacker","roles":{"root":"attacker"},'
        b'"workflow_md":"attacker","package_bytes_b64":"attacker",'
        b'"team_mode":"hybrid","user_id":"attacker"}'
    )
    stripped = playground_proxy._strip_client_content(payload)
    approved = b'{"skill_id":"approved-skill","skill_md":"reviewed content"}'

    async def inject(_body: bytes) -> bytes:
        return approved

    async def forward(request, target, body, extra_headers=None, **kwargs):
        assert body == approved
        assert extra_headers == {"marketplace-user-id": "authenticated-user"}
        return httpx.Response(403)

    with (
        patch.object(playground_proxy, "_inject_skill_content", inject),
        patch.object(playground_proxy, "_forward", forward),
        patch.object(playground_proxy.settings, "playground_daily_limit", 0),
        patch.object(playground_proxy, "_store", return_value=MemoryPlaygroundStateStore()),
    ):
        response = _run(playground_proxy.create_session(
            _request("/api/v1/playground/sessions"),
            AuthContext(is_admin=False, acting_user_id="authenticated-user"),
            db=None,
        ))

    assert stripped == b'{"skill_id": "approved-skill", "user_id": "attacker"}'
    assert response.status_code == 403


def test_missing_session_capability_fails_closed() -> None:
    store = MemoryPlaygroundStateStore()
    with patch.object(playground_proxy, "_store", return_value=store):
        assert not _run(playground_proxy._check_session_token("missing", _request("/?pt=guest")))


def test_proxy_session_routes_use_registered_owner_not_client_header() -> None:
    store = MemoryPlaygroundStateStore()
    _run(store.register_session(
        "session-a", PlaygroundSessionRecord("user-a", token="capability"), 3600,
    ))
    captured = []

    async def forward(request, target, body, extra_headers=None, **kwargs):
        captured.append(extra_headers)
        return httpx.Response(204)

    with (
        patch.object(playground_proxy, "_store", return_value=store),
        patch.object(playground_proxy, "_forward", forward),
    ):
        response = _run(playground_proxy.playground_proxy(
            "sessions/session-a/stream",
            _request("/?pt=capability", {"marketplace-user-id": "attacker"}),
        ))
        assert response.status_code == 204

        _run(store.register_session(
            "session-b", PlaygroundSessionRecord("user-a", token=""), 3600,
        ))
        with pytest.raises(HTTPException) as raised:
            _run(playground_proxy.session_beacon("session-b", _request("/?pt=capability")))
        assert raised.value.status_code == 403

    assert captured == [{"marketplace-user-id": "user-a"}]


def test_session_owner_check_fails_closed_when_record_missing() -> None:
    """归属校验 fail-closed（#261）：会话记录缺失时拒绝。

    记录缺失（Redis 重启/TTL 淘汰/多实例不共享 state store）时拒绝，
    防止仅凭已知 session_id 越权操作他人会话。
    """
    store = MemoryPlaygroundStateStore()
    auth = AuthContext(is_admin=False, acting_user_id="user-a")
    with patch.object(playground_proxy, "_store", return_value=store):
        with pytest.raises(HTTPException) as raised:
            _run(playground_proxy._ensure_session_owner("missing-session", auth))
    assert raised.value.status_code == 404
    assert raised.value.detail["error"] == "session_not_found"


def test_session_owner_check_fails_closed_when_record_has_no_owner() -> None:
    """归属校验 fail-closed（#261）：记录存在但无归属（user_id 为空）同样拒绝。

    孤儿会话不得被任意用户驱动。
    """
    store = MemoryPlaygroundStateStore()
    _run(store.register_session(
        "session-orphan", PlaygroundSessionRecord("", token="capability"), 3600,
    ))
    auth = AuthContext(is_admin=False, acting_user_id="user-a")
    with patch.object(playground_proxy, "_store", return_value=store):
        with pytest.raises(HTTPException) as raised:
            _run(playground_proxy._ensure_session_owner("session-orphan", auth))
    assert raised.value.status_code == 403
    assert raised.value.detail["error"] == "session_orphaned"


def test_session_owner_check_keeps_owner_mismatch_and_admin_exempt() -> None:
    """归属校验（#261）：他人会话仍 403；管理员豁免语义不变。"""
    store = MemoryPlaygroundStateStore()
    _run(store.register_session(
        "session-b", PlaygroundSessionRecord("user-b", token=""), 3600,
    ))
    with patch.object(playground_proxy, "_store", return_value=store):
        with pytest.raises(HTTPException) as raised:
            _run(playground_proxy._ensure_session_owner(
                "session-b", AuthContext(is_admin=False, acting_user_id="user-a"),
            ))
        assert raised.value.status_code == 403
        assert raised.value.detail["error"] == "not_your_session"

        # 管理员豁免不因 fail-closed 收紧而变化
        _run(playground_proxy._ensure_session_owner(
            "session-b", AuthContext(is_admin=True, acting_user_id="admin"),
        ))
