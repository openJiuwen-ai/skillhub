"""HTTP runner for the agentos scan service.

skillhub talks to ``security_skill_scan`` (formerly ``agentos_skill_scan``)
over its REST API.  This module owns the whole request lifecycle:

1. ``POST /scans`` (skill) or ``POST /package-scans`` (package);
2. poll ``GET /scans/{scan_id}`` until the service reports a result;
3. ``DELETE /scans/{scan_id}`` best-effort when skillhub's budget expires,
   so the service stops reading a directory skillhub is about to delete.

The service accepts an uploaded ZIP archive, so skillhub does not need a
shared filesystem with it.  ``skill_dir`` is the path to that archive.
Failures are returned as :class:`FailedScan`; they are never mistaken for a
clean scan with no findings.
"""

from __future__ import annotations

import asyncio
import logging
import time
from collections.abc import Mapping
from dataclasses import dataclass, field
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
    request could not be completed.  Never raises: the scanner protocol
    reports failures through ``ScannerResult.success``.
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
    scan_id: str | None = None

    try:
        async with httpx.AsyncClient(
            base_url=base_url.rstrip("/"),
            headers=headers,
            transport=transport,
        ) as client:
            try:
                with skill_dir.open("rb") as archive:
                    response = await client.post(
                        endpoint,
                        files={
                            "file": (
                                skill_dir.name,
                                archive,
                                "application/zip",
                            )
                        },
                        timeout=_request_timeout(deadline, connect_timeout_seconds),
                    )
            except (OSError, httpx.HTTPError) as exc:
                logger.warning("agentos scan service request failed: %s", exc)
                return _failure(
                    skill_dir,
                    error=f"{type(exc).__name__}: {exc}",
                    error_type="service_unavailable",
                    target_kind=target_kind,
                )

            if response.status_code != 202:
                return _failure_from_response(
                    skill_dir,
                    response,
                    target_kind=target_kind,
                )

            scan_id = _scan_id_from_response(response)
            if not scan_id:
                return _failure(
                    skill_dir,
                    error="agentos scan service returned no scan_id",
                    error_type="invalid_response",
                    target_kind=target_kind,
                )

            terminal = False
            try:
                while True:
                    remaining = deadline - time.monotonic()
                    if remaining <= 0:
                        return _timeout_failure(skill_dir, total_timeout, target_kind)

                    await asyncio.sleep(min(max(poll_interval_seconds, 0.0), remaining))
                    remaining = deadline - time.monotonic()
                    if remaining <= 0:
                        return _timeout_failure(skill_dir, total_timeout, target_kind)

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
                        status = (
                            str(payload.get("status") or "").strip().lower()
                            if isinstance(payload, Mapping)
                            else ""
                        )
                        if status in _PENDING_STATUSES:
                            continue
                        terminal = True
                        return _result_from_payload(
                            payload,
                            skill_dir=skill_dir,
                            target_kind=target_kind,
                        )

                    if response.status_code == 404:
                        detail = _detail_payload(response)
                        if _is_pending_detail(detail):
                            continue
                        terminal = True
                        return _failure_from_response(
                            skill_dir,
                            response,
                            target_kind=target_kind,
                        )

                    terminal = True
                    return _failure_from_response(
                        skill_dir,
                        response,
                        target_kind=target_kind,
                    )
            finally:
                # The service keeps scanning after the client gives up.  Always
                # DELETE a scan that did not reach a terminal result, including
                # poll errors and task cancellation.
                if not terminal:
                    cancel_task = asyncio.create_task(_cancel_scan(client, scan_id))
                    try:
                        await asyncio.shield(cancel_task)
                    except asyncio.CancelledError:
                        # Finish the DELETE before the client context closes,
                        # then preserve the original cancellation.
                        try:
                            await cancel_task
                        except Exception:  # noqa: BLE001 - cleanup must not mask cancellation
                            logger.warning("agentos cancel failed for %s", scan_id)
                        raise
                    except Exception:  # noqa: BLE001 - cleanup must not mask the scan error
                        logger.warning("agentos cancel failed for %s", scan_id)
    except asyncio.CancelledError:
        logger.debug("agentos scan cancelled for %s", skill_dir)
        raise
    except Exception as exc:  # noqa: BLE001 - protocol requires no raises
        logger.exception("agentos scan failed for %s", skill_dir)
        return _failure(
            skill_dir,
            error=f"{type(exc).__name__}: {exc}",
            error_type="exception",
            target_kind=target_kind,
        )


def _request_timeout(deadline: float, connect_timeout_seconds: float) -> httpx.Timeout:
    remaining = max(deadline - time.monotonic(), 0.1)
    return httpx.Timeout(
        remaining,
        connect=min(max(connect_timeout_seconds, 0.1), remaining),
    )


async def _cancel_scan(client: httpx.AsyncClient, scan_id: str) -> None:
    """Best-effort cancellation; older services may not support DELETE yet."""
    try:
        await client.delete(
            f"/scans/{scan_id}",
            timeout=httpx.Timeout(2.0, connect=1.0),
        )
    except httpx.HTTPError as exc:
        logger.warning("agentos scan cancel failed for %s: %s", scan_id, exc)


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
    *,
    skill_dir: Path,
    target_kind: str,
) -> Any:
    if not isinstance(payload, Mapping):
        return _failure(
            skill_dir,
            error="agentos scan service returned a non-object result",
            error_type="invalid_response",
            target_kind=target_kind,
        )

    raw_status = payload.get("status")
    if not isinstance(raw_status, str) or not raw_status.strip():
        return _failure(
            skill_dir,
            error="agentos scan service returned no status",
            error_type="invalid_response",
            target_kind=target_kind,
        )
    status = raw_status.strip().lower()
    if status in _PENDING_STATUSES:
        return _failure(
            skill_dir,
            error=f"agentos scan returned non-terminal status: {status}",
            error_type="invalid_response",
            target_kind=target_kind,
        )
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
            error=f"agentos scan returned unknown status: {status}",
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

    risks = [
        SimpleNamespace(**{k: v for k, v in item.items() if isinstance(k, str) and k.isidentifier()})
        for item in raw_risks
        if isinstance(item, Mapping)
    ]
    stage_durations = payload.get("stage_durations") or {}
    stage_backends = payload.get("stage_backends") or {}
    if not isinstance(stage_durations, Mapping):
        stage_durations = {}
    if not isinstance(stage_backends, Mapping):
        stage_backends = {}
    try:
        overall_confidence = float(payload.get("overall_confidence") or 0.0)
    except (TypeError, ValueError):
        overall_confidence = 0.0
    return SimpleNamespace(
        skill_dir=str(payload.get("skill_dir") or ""),
        dir_hash=str(payload.get("dir_hash") or ""),
        risks=risks,
        overall_risk_level=str(payload.get("overall_risk_level") or "none"),
        overall_confidence=overall_confidence,
        stage_durations=dict(stage_durations),
        flow_used=str(payload.get("flow_used") or ""),
        stage_backends=dict(stage_backends),
        target_kind=str(payload.get("target_kind") or target_kind),
        declaration_doc=str(payload.get("declaration_doc") or ""),
        success=True,
        error="",
        error_type="",
    )


def _failure_from_response(
    skill_dir: Path,
    response: httpx.Response,
    *,
    target_kind: str,
) -> "FailedScan":
    detail = _detail_payload(response)
    error = str(detail.get("error") or f"HTTP {response.status_code}")
    details = detail.get("details")
    if details:
        error = f"{error}: {details}"
    return _failure(
        skill_dir,
        error=error,
        error_type=f"http_{response.status_code}",
        target_kind=target_kind,
    )


def _timeout_failure(skill_dir: Path, timeout: float, target_kind: str) -> "FailedScan":
    return _failure(
        skill_dir,
        error=f"Scan timed out after {timeout}s",
        error_type="timeout",
        target_kind=target_kind,
    )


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

    The REST response has no success flag on old services, so a failure has
    to travel separately.  Without that, "scanned and clean" and "never
    scanned" are the same thing to the caller - a silent false negative on a
    security check.
    """

    skill_dir: str
    dir_hash: str = ""
    risks: list = field(default_factory=list)
    overall_risk_level: str = "none"
    overall_confidence: float = 0.0
    stage_durations: dict = field(default_factory=dict)
    stage_backends: dict = field(default_factory=dict)
    flow_used: str = ""
    target_kind: str = ""
    success: bool = False
    error: str = ""
    error_type: str = ""
