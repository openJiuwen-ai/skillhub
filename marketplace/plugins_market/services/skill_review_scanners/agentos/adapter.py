"""Adapter: scanner service domain types → scanner domain types.

Provides three conversion functions:

- ``finding_to_scanner_finding`` — agentos ``Finding`` → ``ScannerFinding``
- ``audit_event_to_scanner_event`` — agentos ``AuditEvent`` → ``ScannerAuditEvent``
- ``scan_result_to_metadata`` — agentos ``ScanResult`` → metadata dict
"""

from __future__ import annotations

import hashlib
from typing import Any, Mapping

from plugins_market.services.skill_review_scanners.base import ScannerFinding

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


def _refers_to_text(value: Any) -> str:
    if isinstance(value, bytes):
        return value.decode("utf-8", errors="replace")
    if isinstance(value, str):
        return value
    if isinstance(value, (list, tuple, set)):
        return ",".join(str(item) for item in value)
    return "" if value is None else str(value)


def _confidence(value: Any) -> float:
    try:
        return float(value)
    except (TypeError, ValueError):
        return 0.0


def finding_to_scanner_finding(f: Any) -> ScannerFinding:
    """Convert an agentos ``Finding`` to a scanner-domain ``ScannerFinding``.

    Handling:
    - ``evidence`` longer than 500 characters is truncated with ``"..."``.
    - ``refers_to`` (a tuple) is serialised as a comma-separated string in
      the ``extra`` dict.
    - ``severity`` is passed through as-is (the mapper stage translates it
      to skillhub severity levels).
    - The agentos ``stage`` and ``rule_id`` are forwarded in ``extra`` so
      the mapper can use them for ``category`` / ``capability``.
    """
    evidence = getattr(f, "evidence", None)
    if isinstance(evidence, str) and len(evidence) > _EVIDENCE_MAX_CHARS:
        evidence = evidence[:_EVIDENCE_MAX_CHARS] + "..."

    internal = getattr(f, "internal", None)
    if not isinstance(internal, Mapping):
        internal = {}
    stage = str(internal.get("stage", getattr(f, "stage", "")) or "")
    refers_to = _refers_to_text(
        internal.get("refers_to", getattr(f, "refers_to", ()))
    )
    verdict = internal.get("verdict", getattr(f, "verdict", None))
    rule_id = str(getattr(f, "rule_id", "") or "")

    extra: dict[str, Any] = {
        "rule_id": rule_id,
        "stage": stage,
        "refers_to": refers_to,
        "category": str(getattr(f, "category", "") or ""),
    }
    if verdict is not None:
        extra["verdict"] = str(verdict)

    return ScannerFinding(
        finding_id=_stable_finding_id(f),
        severity=str(getattr(f, "severity", "") or ""),
        confidence=_confidence(getattr(f, "confidence", 0.0)),
        file_path=getattr(f, "file_path", None),
        line_number=getattr(f, "line_number", None),
        evidence=evidence,
        title=rule_id,
        description=str(getattr(f, "risk_point", "") or rule_id),
        extra=extra,
    )


def scan_result_to_metadata(sr: Any) -> dict[str, Any]:
    """Extract non-finding metadata from an agentos ``ScanResult``.

    Returns a dict suitable for ``raw_output_json["scanner_metadata"]``.
    Findings are **not** included — they follow the ``ScannerFinding`` path.

    ``target_kind`` is the kind the scanner detected for the target
    (``"skill"`` / ``"package"``).  It is read defensively so a result
    from an older scanner without the field still converts.
    """
    return {
        "skill_dir": getattr(sr, "skill_dir", ""),
        "dir_hash": getattr(sr, "dir_hash", ""),
        "overall_risk_level": getattr(sr, "overall_risk_level", ""),
        "overall_confidence": getattr(sr, "overall_confidence", 0),
        "flow_used": getattr(sr, "flow_used", ""),
        "target_kind": getattr(sr, "target_kind", ""),
        "stage_durations": _as_dict(getattr(sr, "stage_durations", None)),
        "stage_backends": _as_dict(getattr(sr, "stage_backends", None)),
    }


def _as_dict(value: Any) -> dict[str, Any]:
    return dict(value) if isinstance(value, Mapping) else {}
