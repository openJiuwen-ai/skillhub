"""AgentOS scanner implementation."""

from __future__ import annotations

import hashlib
import logging
from pathlib import Path
from typing import Any

from plugins_market.core.config import settings
from plugins_market.services.skill_review_scanners.base import (
    ScannerFinding,
    ScannerResult,
)

logger = logging.getLogger(__name__)

_EVIDENCE_MAX_CHARS = 500


def _stable_finding_id(f: Any) -> str:
    """Build a stable, unique ID for findings that reuse LLM rule IDs."""
    parts = (
        str(getattr(f, "rule_id", "") or ""),
        str(getattr(f, "file_path", "") or ""),
        str(getattr(f, "line_number", "") or ""),
        str(getattr(f, "risk_point", "") or ""),
        str(getattr(f, "evidence", "") or ""),
    )
    digest = hashlib.sha256("\x00".join(parts).encode("utf-8")).hexdigest()[:12]
    return f"{getattr(f, 'rule_id', '') or 'finding'}:{digest}"


def finding_to_scanner_finding(f: Any) -> ScannerFinding:
    """Convert an agentos ``Finding`` (REST shape) into a ScannerFinding.

    Long evidence is truncated; ``rule_id`` and the normalized ``category``
    travel in ``extra`` so the mapper can route on category and keep the raw
    rule id for diagnostics.
    """
    evidence = getattr(f, "evidence", None)
    if isinstance(evidence, str) and len(evidence) > _EVIDENCE_MAX_CHARS:
        evidence = evidence[:_EVIDENCE_MAX_CHARS] + "..."

    rule_id = str(getattr(f, "rule_id", "") or "")

    return ScannerFinding(
        finding_id=_stable_finding_id(f),
        severity=str(getattr(f, "severity", "") or ""),
        file_path=getattr(f, "file_path", None),
        line_number=getattr(f, "line_number", None),
        evidence=evidence,
        title=rule_id,
        description=str(getattr(f, "risk_point", "") or rule_id),
        extra={
            "rule_id": rule_id,
            "category": str(getattr(f, "category", "") or ""),
        },
    )


SCANNER_NAME = "agentos"


async def run_agentos_scan(archive_path: Path, target_kind: str = "skill") -> ScannerResult:
    """Scan one archive via the AgentOS service.

    Never raises: failures surface as ``ScannerResult(success=False)``.
    """
    from plugins_market.services.skill_review_scanners.agentos_runner import (
        FailedScan,
        _run_agentos_scan,
    )

    try:
        agentos_result = await _run_agentos_scan(
            skill_dir=archive_path,
            target_kind=target_kind,
            base_url=settings.agentos_scan_url,
            auth_token=settings.agentos_scan_auth_token,
        )
        if isinstance(agentos_result, FailedScan):
            return ScannerResult(
                scanner_name=SCANNER_NAME,
                success=False,
                findings=[],
                error=agentos_result.error or None,
                error_type=agentos_result.error_type or None,
            )
        findings: list[ScannerFinding] = []
        for finding in agentos_result.risks:
            converted = finding_to_scanner_finding(finding)
            converted.extra["target_kind"] = target_kind
            findings.append(converted)
        return ScannerResult(scanner_name=SCANNER_NAME, success=True, findings=findings)
    except Exception as exc:  # noqa: BLE001 - failures must not look like clean scans
        logger.exception("run_agentos_scan() failed: %s", exc)
        return ScannerResult(
            scanner_name=SCANNER_NAME,
            success=False,
            findings=[],
            error=f"{type(exc).__name__}: {exc}",
            error_type="exception",
        )


__all__ = [
    "finding_to_scanner_finding",
    "run_agentos_scan",
]
