# 用例需要清理模块级后台任务集合；这是进程内测试状态，没有对外清理入口。
# pylint: disable=protected-access

from __future__ import annotations

import asyncio
import dataclasses
import sys
import types
from pathlib import Path

if "skill_runner" not in sys.modules:
    _pkg = types.ModuleType("skill_runner")
    _pkg.__path__ = [str(Path(__file__).resolve().parents[2])]
    sys.modules["skill_runner"] = _pkg

import httpx
import pytest

from skill_runner import app as runner_app
from skill_runner.executor import SandboxExecutor
from skill_runner.models import SessionStatus


_CONTROL_TOKEN = "test-control-plane-secret"


@pytest.fixture
def control_token(monkeypatch):
    monkeypatch.setattr(
        runner_app, "settings",
        dataclasses.replace(runner_app.settings, control_api_token=_CONTROL_TOKEN),
    )
    return {"Authorization": f"Bearer {_CONTROL_TOKEN}"}


@pytest.fixture(autouse=True)
def clear_sessions():
    async def cleanup():
        for session in await runner_app.store.snapshot():
            await runner_app.store.end(session.session_id)
        runner_app._drive_tasks.clear()
        for task in list(runner_app._bg_tasks):
            task.cancel()
        if runner_app._bg_tasks:
            await asyncio.gather(*runner_app._bg_tasks, return_exceptions=True)
        runner_app._bg_tasks.clear()

    asyncio.run(cleanup())
    yield
    asyncio.run(cleanup())


class FakeExecutor(SandboxExecutor):
    def __init__(self) -> None:
        self.destroyed: list[str] = []
        self.uploads: list[str] = []

    async def create(self, session) -> None:
        session.status = SessionStatus.READY
        session.events.put_nowait({"type": "ready"})

    async def run_turn(self, session, message):
        yield {"type": "text", "text": "test reply"}

    async def destroy(self, session) -> None:
        self.destroyed.append(session.session_id)

    async def put_file(self, session, filename: str, content: bytes):
        self.uploads.append(filename)
        return {"path": f"uploads/{filename}", "size": len(content)}


@pytest.fixture
def authenticated_executor(monkeypatch, control_token):
    executor = FakeExecutor()
    tasks: set[asyncio.Task] = set()

    def track(coro):
        task = asyncio.create_task(coro)
        tasks.add(task)
        task.add_done_callback(tasks.discard)
        return task

    monkeypatch.setattr(runner_app, "_executor", executor)
    monkeypatch.setattr(runner_app, "_fire_and_track", track)
    yield executor
    for task in list(tasks):
        task.cancel()
    if tasks:
        asyncio.run(asyncio.gather(*tasks, return_exceptions=True))


def create_session(headers, *, skill_md="approved by proxy") -> httpx.Response:
    async def request():
        transport = httpx.ASGITransport(app=runner_app.app)
        async with httpx.AsyncClient(transport=transport, base_url="http://runner") as client:
            return await client.post(
                "/api/v1/playground/sessions",
                headers=headers,
                json={"skill_id": "test-skill", "skill_md": skill_md},
            )
    return asyncio.run(request())


def test_control_plane_rejects_missing_and_wrong_credentials() -> None:
    assert create_session({}).status_code == 401
    assert create_session({"Authorization": "Bearer wrong"}).status_code == 401


def test_health_and_llm_token_realms_remain_separate(control_token) -> None:
    async def request():
        transport = httpx.ASGITransport(app=runner_app.app)
        async with httpx.AsyncClient(transport=transport, base_url="http://runner") as client:
            health = await client.get("/health")
            llm = await client.post("/internal/llm/chat/completions", headers=control_token)
            return health, llm

    health, llm = asyncio.run(request())
    assert health.status_code == 200
    assert llm.status_code == 401


def test_authenticated_create_uses_internal_identity_not_json(authenticated_executor) -> None:
    response = create_session({
        "Authorization": f"Bearer {_CONTROL_TOKEN}",
        "marketplace-user-id": "user-a",
    })
    assert response.status_code == 200, response.text
    session_id = response.json()["session_id"]

    async def inspect():
        return await runner_app.store.get(session_id)

    session = asyncio.run(inspect())
    assert session.user_id == "user-a"
    assert session.system_prompt

    async def reject_spoofed_body():
        transport = httpx.ASGITransport(app=runner_app.app)
        async with httpx.AsyncClient(transport=transport, base_url="http://runner") as client:
            return await client.post(
                "/api/v1/playground/sessions",
                headers={"Authorization": f"Bearer {_CONTROL_TOKEN}", "marketplace-user-id": "user-a"},
                json={"skill_id": "test-skill", "user_id": "attacker"},
            )

    assert asyncio.run(reject_spoofed_body()).status_code == 422


def test_control_plane_rejects_missing_identity(control_token) -> None:
    async def request():
        transport = httpx.ASGITransport(app=runner_app.app)
        async with httpx.AsyncClient(transport=transport, base_url="http://runner") as client:
            return await client.post(
                "/api/v1/playground/sessions",
                headers=control_token,
                json={"skill_id": "test-skill"},
            )

    assert asyncio.run(request()).status_code == 403


def test_cross_user_control_plane_operations_are_denied(authenticated_executor) -> None:
    sid = create_session({
        "Authorization": f"Bearer {_CONTROL_TOKEN}",
        "marketplace-user-id": "user-a",
    }).json()["session_id"]

    async def requests():
        responses = []
        for method, suffix, headers, payload in [
            ("GET", "", "wrong", None),
            ("POST", "/messages", "wrong", {"content": "hi"}),
            ("GET", "/stream", "wrong", None),
            ("DELETE", "", "wrong", None),
            ("POST", "/files", "wrong", {"filename": "data.txt", "content_b64": "aGVsbG8="}),
            ("GET", "", "owner", None),
            ("POST", "/files", "owner", {"filename": "data.txt", "content_b64": "aGVsbG8="}),
            ("DELETE", "", "owner", None),
        ]:
            transport = httpx.ASGITransport(app=runner_app.app)
            async with httpx.AsyncClient(transport=transport, base_url="http://runner") as client:
                identity = "user-a" if headers == "owner" else "user-b"
                response = await client.request(
                    method,
                    f"/api/v1/playground/sessions/{sid}{suffix}",
                    headers={"Authorization": f"Bearer {_CONTROL_TOKEN}", "marketplace-user-id": identity},
                    json=payload,
                )
                responses.append(response)
        return responses

    responses = asyncio.run(requests())
    assert [r.status_code for r in responses[:5]] == [403, 403, 403, 403, 403]
    assert responses[5].status_code == 200
    assert responses[6].status_code == 200
    assert responses[7].status_code == 204
    assert sid in authenticated_executor.destroyed
