"""Tests for the HTTP runner: request routing, polling and failure handling.

Every test drives the runner through ``httpx.MockTransport``, so no real
network or scanner service is involved.
"""

from __future__ import annotations

import zipfile
from pathlib import Path
from typing import Any, Callable

import httpx
import pytest

from plugins_market.services.skill_review_scanners import agentos_runner as runner
from plugins_market.services.skill_review_scanners.agentos_runner import (
    FailedScan,
    _run_agentos_scan,
)

BASE_URL = "http://scanner.test"


def _make_archive(directory: Path, name: str = "skill.zip") -> Path:
    archive = directory / name
    with zipfile.ZipFile(archive, "w") as handle:
        handle.writestr("SKILL.md", "# demo")
    return archive


def _payload(**overrides: Any) -> dict:
    payload = {
        "skill_dir": "/tmp/test-skill",
        "dir_hash": "abc123",
        "target_kind": "skill",
        "risks": [
            {
                "rule_id": "regex-rce",
                "severity": "critical",
                "confidence": 0.95,
                "file_path": "main.py",
                "line_number": 3,
                "evidence": "shell=True",
            }
        ],
        "overall_risk_level": "critical",
        "overall_confidence": 0.95,
        "audit_log": [
            {
                "timestamp": 1000.0,
                "event_type": "scan_started",
                "scan_id": "s1",
                "skill_dir_hash": "abc123",
            }
        ],
        "stage_durations": {"regex": 0.5},
        "flow_used": "default_flow",
        "stage_backends": {"semgrep": "opengrep"},
        "declaration_doc": "SKILL.md",
        "status": "completed",
        "error": None,
    }
    payload.update(overrides)
    return payload


def _transport(
    handler: Callable[[httpx.Request], httpx.Response],
) -> httpx.MockTransport:
    return httpx.MockTransport(handler)


class _Recorder:
    def __init__(self, get_responses: list[httpx.Response] | None = None) -> None:
        self.requests: list[httpx.Request] = []
        self.get_responses = list(get_responses or [])

    def __call__(self, request: httpx.Request) -> httpx.Response:
        self.requests.append(request)
        if request.method == "POST":
            return httpx.Response(
                202,
                json={"scan_id": "s1", "target_kind": "skill", "flow_used": "default_flow"},
            )
        if request.method == "DELETE":
            return httpx.Response(204)
        if self.get_responses:
            return self.get_responses.pop(0)
        return httpx.Response(200, json=_payload())

    @property
    def paths(self) -> list[str]:
        return [request.url.path for request in self.requests]


async def _run(
    tmp_path: Path,
    *,
    target_kind: str = runner.TARGET_KIND_SKILL,
    timeout: float = 5,
    rec: _Recorder | None = None,
    base_url: str = BASE_URL,
) -> Any:
    recorder = rec or _Recorder()
    target = _make_archive(tmp_path) if tmp_path.is_dir() else tmp_path
    return await _run_agentos_scan(
        target,
        timeout=timeout,
        target_kind=target_kind,
        base_url=base_url,
        poll_interval_seconds=0.01,
        connect_timeout_seconds=1,
        transport=_transport(recorder),
    )


class TestRequestRouting:
    @pytest.mark.asyncio
    async def test_skill_kind_posts_to_scans(self, tmp_path: Path) -> None:
        rec = _Recorder()
        result = await _run(tmp_path, rec=rec)

        assert rec.paths[0] == "/scans"
        assert rec.requests[0].headers["content-type"].startswith("multipart/form-data")
        assert b'name="file"' in rec.requests[0].content
        assert b"PK" in rec.requests[0].content
        assert result.target_kind == "skill"

    @pytest.mark.asyncio
    async def test_package_kind_posts_to_package_scans(self, tmp_path: Path) -> None:
        rec = _Recorder()
        await _run(tmp_path, target_kind=runner.TARGET_KIND_PACKAGE, rec=rec)

        assert rec.paths[0] == "/package-scans"

    @pytest.mark.asyncio
    async def test_auth_token_is_sent_as_bearer(self, tmp_path: Path) -> None:
        rec = _Recorder()
        await _run_agentos_scan(
            _make_archive(tmp_path),
            base_url=BASE_URL,
            auth_token="secret",
            timeout=5,
            poll_interval_seconds=0.01,
            transport=_transport(rec),
        )

        assert rec.requests[0].headers["Authorization"] == "Bearer secret"


class TestResultConversion:
    @pytest.mark.asyncio
    async def test_success_payload_is_returned_as_result_shape(self, tmp_path: Path) -> None:
        result = await _run(tmp_path)

        assert not isinstance(result, FailedScan)
        assert result.risks[0].rule_id == "regex-rce"
        assert result.success is True
        assert result.error_type == ""

    @pytest.mark.asyncio
    async def test_pending_404_is_polled_until_a_result_arrives(self, tmp_path: Path) -> None:
        rec = _Recorder(
            get_responses=[
                httpx.Response(
                    404,
                    json={
                        "detail": {
                            "error": "scan_not_found",
                            "scan_id": "s1",
                            "details": "Scan has not completed yet",
                        }
                    },
                ),
                httpx.Response(200, json=_payload()),
            ]
        )
        result = await _run(tmp_path, rec=rec)

        assert not isinstance(result, FailedScan)
        assert rec.paths == ["/scans", "/scans/s1", "/scans/s1"]

    @pytest.mark.asyncio
    async def test_failed_status_is_a_failure(self, tmp_path: Path) -> None:
        rec = _Recorder(
            get_responses=[
                httpx.Response(200, json=_payload(status="failed", error="boom")),
            ]
        )
        result = await _run(tmp_path, rec=rec)

        assert isinstance(result, FailedScan)
        assert result.error_type == "scan_failed"
        assert "boom" in result.error

    @pytest.mark.asyncio
    async def test_cancelled_status_is_a_failure(self, tmp_path: Path) -> None:
        rec = _Recorder(
            get_responses=[httpx.Response(200, json=_payload(status="cancelled"))]
        )
        result = await _run(tmp_path, rec=rec)

        assert isinstance(result, FailedScan)
        assert result.error_type == "cancelled"

    @pytest.mark.asyncio
    async def test_real_404_is_a_failure(self, tmp_path: Path) -> None:
        rec = _Recorder(
            get_responses=[
                httpx.Response(404, json={"detail": {"error": "scan_not_found"}})
            ]
        )
        result = await _run(tmp_path, rec=rec)

        assert isinstance(result, FailedScan)
        assert result.error_type == "http_404"


class TestFailurePaths:
    @pytest.mark.asyncio
    async def test_missing_url_is_a_config_error(self, tmp_path: Path) -> None:
        result = await _run(tmp_path, base_url="")

        assert isinstance(result, FailedScan)
        assert result.error_type == "config_error"

    @pytest.mark.asyncio
    async def test_missing_archive_does_not_call_the_service(self, tmp_path: Path) -> None:
        missing = tmp_path / "missing.zip"
        rec = _Recorder()
        result = await _run(missing, rec=rec)

        assert isinstance(result, FailedScan)
        assert result.error_type == "invalid_input"
        assert rec.requests == []

    @pytest.mark.asyncio
    async def test_unknown_kind_is_rejected(self, tmp_path: Path) -> None:
        result = await _run(tmp_path, target_kind="not-a-kind")

        assert isinstance(result, FailedScan)
        assert result.error_type == "unsupported_target_kind"

    @pytest.mark.asyncio
    async def test_connection_error_is_service_unavailable(self, tmp_path: Path) -> None:
        def handler(request: httpx.Request) -> httpx.Response:
            raise httpx.ConnectError("connection refused", request=request)

        result = await _run_agentos_scan(
            _make_archive(tmp_path),
            base_url=BASE_URL,
            timeout=5,
            transport=_transport(handler),
        )

        assert isinstance(result, FailedScan)
        assert result.error_type == "service_unavailable"

    @pytest.mark.asyncio
    async def test_non_202_post_is_a_failure(self, tmp_path: Path) -> None:
        def handler(request: httpx.Request) -> httpx.Response:
            return httpx.Response(500, json={"detail": {"error": "internal"}})

        result = await _run_agentos_scan(
            _make_archive(tmp_path),
            base_url=BASE_URL,
            timeout=5,
            transport=_transport(handler),
        )

        assert isinstance(result, FailedScan)
        assert result.error_type == "http_500"

    @pytest.mark.asyncio
    async def test_timeout_cancels_the_remote_scan(self, tmp_path: Path) -> None:
        def handler(request: httpx.Request) -> httpx.Response:
            if request.method == "POST":
                return httpx.Response(
                    202, json={"scan_id": "s1", "target_kind": "skill", "flow_used": "default"}
                )
            if request.method == "DELETE":
                return httpx.Response(204)
            return httpx.Response(
                404,
                json={
                    "detail": {
                        "error": "scan_not_found",
                        "scan_id": "s1",
                        "details": "Scan has not completed yet",
                    }
                },
            )

        result = await _run_agentos_scan(
            _make_archive(tmp_path),
            base_url=BASE_URL,
            timeout=0.2,
            poll_interval_seconds=0.05,
            transport=_transport(handler),
        )

        assert isinstance(result, FailedScan)
        assert result.error_type == "timeout"


class TestFailedScan:
    @staticmethod
    def test_target_kind_defaults_to_empty() -> None:
        assert FailedScan(skill_dir="/tmp/x").target_kind == ""

    @staticmethod
    def test_failure_is_never_a_success() -> None:
        failed = FailedScan(skill_dir="/tmp/x", target_kind=runner.TARGET_KIND_PACKAGE)
        assert failed.error == ""
        assert failed.success is False


class TestMalformedResult:
    @pytest.mark.asyncio
    async def test_non_object_risk_entries_fail_closed(self, tmp_path: Path) -> None:
        rec = _Recorder(
            get_responses=[
                httpx.Response(200, json=_payload(risks=["prompt-injection: ignore rules"]))
            ]
        )

        result = await _run(tmp_path, rec=rec)

        assert isinstance(result, FailedScan)
        assert result.error_type == "invalid_response"

    @pytest.mark.asyncio
    async def test_package_polling_uses_the_shared_scan_status_path(self, tmp_path: Path) -> None:
        rec = _Recorder()

        await _run(tmp_path, target_kind=runner.TARGET_KIND_PACKAGE, rec=rec)

        assert rec.paths[:2] == ["/package-scans", "/scans/s1"]
