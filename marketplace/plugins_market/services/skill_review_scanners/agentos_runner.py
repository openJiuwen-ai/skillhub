"""HTTP runner for the agentos scan service.

skillhub talks to ``security_skill_scan`` over its REST API:

1. ``POST /scans`` (skill) or ``POST /package-scans`` (package) with the
   uploaded ZIP archive;
2. poll ``GET /scans/{scan_id}`` until the service reports a result;
3. best-effort ``DELETE /scans/{scan_id}`` when skillhub gives up waiting.

Failures are returned as :class:`FailedScan`; they are never mistaken for a
clean scan with no findings.
"""

from __future__ import annotations

import asyncio
import contextlib
import logging
import time
from collections.abc import Mapping
from dataclasses import dataclass
from pathlib import Path
from types import SimpleNamespace
from typing import Any

import httpx

logger = logging.getLogger(__name__)

_PENDING_STATUSES = frozenset({"queued", "running", "pending", "in_progress"})
_SUCCESS_STATUSES = frozenset({"completed", "success", "succeeded"})

TARGET_KIND_SKILL = "skill"
TARGET_KIND_PACKAGE = "package"

_ENDPOINTS = {
    TARGET_KIND_SKILL: "/scans",
    TARGET_KIND_PACKAGE: "/package-scans",
}

_PENDING_DETAIL = "Scan has not completed yet"


async def _run_agentos_scan(
    skill_dir: Path,
    timeout: float = 300,
    target_kind: str = TARGET_KIND_SKILL,
    *,
    base_url: str = "",
    auth_token: str = "",
    poll_interval_seconds: float = 1.0,
    connect_timeout_seconds: float = 5.0,
    transport: httpx.AsyncBaseTransport | None = None,
) -> Any:
    """Run one scan through the agentos HTTP service.

    Returns a result-shaped object on success, or :class:`FailedScan` when the
    scan could not be completed.  Unexpected exceptions propagate to the
    caller, which turns them into scanner failures.
    """
    if not base_url.strip():
        return _failure(
            skill_dir,
            error="SCANNER_AGENTOS_URL is not configured",
            error_type="config_error",
            target_kind=target_kind,
        )
    if not skill_dir.is_file():
        return _failure(
            skill_dir,
            error=f"Skill archive does not exist: {skill_dir}",
            error_type="invalid_input",
            target_kind=target_kind,
        )
    endpoint = _ENDPOINTS.get(target_kind)
    if endpoint is None:
        return _failure(
            skill_dir,
            error=f"Unsupported target kind: {target_kind!r}",
            error_type="unsupported_target_kind",
            target_kind=target_kind,
        )

    headers = {"Authorization": f"Bearer {auth_token}"} if auth_token else {}
    total_timeout = max(float(timeout), 0.1)
    deadline = time.monotonic() + total_timeout

    async with httpx.AsyncClient(
        base_url=base_url.rstrip("/"),
        headers=headers,
        transport=transport,
    ) as client:
        scan_id: str | None = None
        terminal = False
        try:
            try:
                with skill_dir.open("rb") as archive:
                    response = await client.post(
                        endpoint,
                        files={
                            "file": (skill_dir.name, archive, "application/zip"),
                        },
                        timeout=_request_timeout(deadline, connect_timeout_seconds),
                    )
            except (OSError, httpx.HTTPError) as exc:
                logger.warning("agentos scan request failed: %s", exc)
                return _failure(
                    skill_dir,
                    error=f"{type(exc).__name__}: {exc}",
                    error_type="service_unavailable",
                    target_kind=target_kind,
                )

            if response.status_code != 202:
                return _failure_from_response(skill_dir, response, target_kind)

            scan_id = _scan_id_from_response(response)
            if not scan_id:
                return _failure(
                    skill_dir,
                    error="agentos scan service returned no scan_id",
                    error_type="invalid_response",
                    target_kind=target_kind,
                )

            while True:
                remaining = deadline - time.monotonic()
                if remaining <= 0:
                    return _failure(
                        skill_dir,
                        error=f"Scan timed out after {total_timeout}s",
                        error_type="timeout",
                        target_kind=target_kind,
                    )
                await asyncio.sleep(min(max(poll_interval_seconds, 0.0), remaining))
                try:
                    response = await client.get(
                        f"/scans/{scan_id}",
                        timeout=_request_timeout(deadline, connect_timeout_seconds),
                    )
                except httpx.HTTPError as exc:
                    logger.warning("agentos scan poll failed: %s", exc)
                    return _failure(
                        skill_dir,
                        error=f"{type(exc).__name__}: {exc}",
                        error_type="service_unavailable",
                        target_kind=target_kind,
                    )

                if response.status_code == 200:
                    payload = response.json()
                    status = _status_of(payload)
                    if status in _PENDING_STATUSES:
                        continue
                    terminal = True
                    return _result_from_payload(payload, skill_dir, target_kind)

                if (
                    response.status_code == 404
                    and _is_pending_detail(_detail_payload(response))
                ):
                    continue

                terminal = True
                return _failure_from_response(skill_dir, response, target_kind)
        finally:
            # The service keeps scanning after the client gives up; ask it to
            # stop when we never saw a terminal result.
            if scan_id is not None and not terminal:
                with contextlib.suppress(Exception):
                    await client.delete(
                        f"/scans/{scan_id}",
                        timeout=httpx.Timeout(2.0, connect=1.0),
                    )


def _status_of(payload: Any) -> str:
    if not isinstance(payload, Mapping):
        return ""
    return str(payload.get("status") or "").strip().lower()


def _request_timeout(deadline: float, connect_timeout_seconds: float) -> httpx.Timeout:
    remaining = max(deadline - time.monotonic(), 0.1)
    return httpx.Timeout(
        remaining,
        connect=min(max(connect_timeout_seconds, 0.1), remaining),
    )


def _scan_id_from_response(response: httpx.Response) -> str | None:
    try:
        payload = response.json()
    except ValueError:
        return None
    if not isinstance(payload, Mapping):
        return None
    scan_id = payload.get("scan_id")
    return str(scan_id) if scan_id else None


def _detail_payload(response: httpx.Response) -> Mapping[str, Any]:
    try:
        payload = response.json()
    except ValueError:
        return {}
    if not isinstance(payload, Mapping):
        return {}
    detail = payload.get("detail")
    return detail if isinstance(detail, Mapping) else payload


def _is_pending_detail(detail: Mapping[str, Any]) -> bool:
    return (
        detail.get("error") == "scan_not_found"
        and detail.get("details") == _PENDING_DETAIL
    )


def _result_from_payload(
    payload: Any,
    skill_dir: Path,
    target_kind: str,
) -> Any:
    status = _status_of(payload)
    if status == "failed":
        return _failure(
            skill_dir,
            error=str(payload.get("error") or "agentos scan failed"),
            error_type="scan_failed",
            target_kind=target_kind,
        )
    if status == "cancelled":
        return _failure(
            skill_dir,
            error=str(payload.get("error") or "agentos scan was cancelled"),
            error_type="cancelled",
            target_kind=target_kind,
        )
    if status not in _SUCCESS_STATUSES:
        return _failure(
            skill_dir,
            error=f"agentos scan returned unexpected status: {status or 'missing'}",
            error_type="invalid_response",
            target_kind=target_kind,
        )

    raw_risks = payload.get("risks")
    if not isinstance(raw_risks, list):
        return _failure(
            skill_dir,
            error="agentos scan returned non-list risks",
            error_type="invalid_response",
            target_kind=target_kind,
        )

    if any(not isinstance(item, Mapping) for item in raw_risks):
        return _failure(
            skill_dir,
            error="agentos scan returned non-object risk entries",
            error_type="invalid_response",
            target_kind=target_kind,
        )
    risks = [
        SimpleNamespace(
            **{
                key: value
                for key, value in item.items()
                if isinstance(key, str) and key.isidentifier()
            }
        )
        for item in raw_risks
    ]
    return SimpleNamespace(
        risks=risks,
        target_kind=str(payload.get("target_kind") or target_kind),
        success=True,
        error="",
        error_type="",
    )


def _failure_from_response(
    skill_dir: Path,
    response: httpx.Response,
    target_kind: str,
) -> "FailedScan":
    detail = _detail_payload(response)
    error = str(detail.get("error") or f"HTTP {response.status_code}")
    details = detail.get("details")
    if details:
        error = f"{error}: {details}"
    return _failure(skill_dir, error=error, error_type=f"http_{response.status_code}", target_kind=target_kind)


def _failure(
    skill_dir: Path,
    *,
    error: str,
    error_type: str,
    target_kind: str,
) -> "FailedScan":
    return FailedScan(
        skill_dir=str(skill_dir),
        error=error,
        error_type=error_type,
        target_kind=target_kind,
    )


@dataclass
class FailedScan:
    """A scan that produced no findings, carrying why it did not run.

    Without that, "scanned and clean" and "never scanned" are the same thing
    to the caller - a silent false negative on a security check.
    """

    skill_dir: str = ""
    error: str = ""
    error_type: str = ""
    target_kind: str = ""
    success: bool = False
