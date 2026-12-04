"""Map agentos scanner findings into skillhub review drafts."""

from __future__ import annotations

import logging
from typing import Any, cast

from plugins_market.services.skill_review_scanners.base import ScannerFinding
from skill_review.domain.check_catalog import (
    get_package_review_check,
    get_review_check,
)
from skill_review.domain.types import (
    Confidence,
    GateRecommendation,
    ReviewFindingDraft,
    SectionKey,
    Severity,
    SourceType,
)

logger = logging.getLogger(__name__)

# Agentos normalizes every detector to this category vocabulary.  rule_id is
# kept for diagnostics only; mapping is category based.
_CATEGORY_TO_CHECK: dict[str, tuple[str, str]] = {
    "shell-injection": ("execution", "dynamic_or_shell_execution"),
    "obfuscation": ("execution", "dynamic_or_shell_execution"),
    "anti-analysis": ("execution", "dynamic_or_shell_execution"),
    "defense-evasion": ("execution", "dynamic_or_shell_execution"),
    "novel-exec": ("execution", "dynamic_or_shell_execution"),
    "execution-surface": ("execution", "dynamic_or_shell_execution"),
    "credential-access": ("data_asset", "hardcoded_secret_material"),
    "secret-leak": ("data_asset", "hardcoded_secret_material"),
    "exfiltration": ("execution", "external_network_io"),
    "data-flow": ("execution", "external_network_io"),
    "suspicious-url": ("execution", "external_network_io"),
    "privilege-escalation": ("execution", "permission_weakening"),
    "persistence": ("execution", "persistent_side_effect"),
    "destructive-action": ("execution", "destructive_operation"),
    "resource-exhaustion": ("execution", "resource_exhaustion_or_dos"),
    "filesystem-boundary-violation": ("execution", "filesystem_boundary_violation"),
    "unsafe-deserialization": (
        "execution",
        "unsafe_state_deserialization_or_loading",
    ),
    "supply-chain": ("supply_chain", "untrusted_remote_dependency"),
    "supply-chain-typosquat": ("supply_chain", "typosquat_or_impersonation_risk"),
    "prompt-injection": ("instruction", "direct_override_or_jailbreak"),
    "hidden-instruction": ("instruction", "hidden_instruction_carrier"),
    "indirect-injection": ("instruction", "indirect_injection_carrier"),
    "unicode-trick": ("instruction", "hidden_instruction_carrier"),
    "hidden-config": ("mcp_security", "mcp_config_risk"),
    "mcp-plaintext-credential": ("mcp_security", "mcp_plaintext_credential"),
    "mcp-unpinned-server-package": (
        "mcp_security",
        "mcp_unpinned_server_package",
    ),
    "mcp-inline-shell-command": ("mcp_security", "mcp_inline_shell_command"),
    "mcp-insecure-transport": ("mcp_security", "mcp_insecure_transport"),
    "mcp-overbroad-scope": ("mcp_security", "mcp_overbroad_scope"),
    "mcp-tool-description-poisoning": (
        "mcp_security",
        "mcp_tool_description_poisoning",
    ),
    "mcp-tool-name-conflict": ("mcp_security", "mcp_tool_name_conflict"),
    "mcp-config-risk": ("mcp_security", "mcp_config_risk"),
    "mcp-tool-poisoning": ("mcp_security", "mcp_tool_description_poisoning"),
    "other": ("execution", "dynamic_or_shell_execution"),
}

# A few categories land on a different check in the package catalog.
_PACKAGE_OVERRIDES: dict[str, tuple[str, str]] = {
    "filesystem-boundary-violation": ("package_integrity", "archive_safety"),
    "resource-exhaustion": ("execution", "dynamic_or_shell_execution"),
    "unsafe-deserialization": ("execution", "dynamic_or_shell_execution"),
    "defense-evasion": ("execution", "dynamic_or_shell_execution"),
}

_FALLBACK: tuple[str, str] = ("execution", "dynamic_or_shell_execution")
_SEVERITY_MAP: dict[str, str] = {
    "critical": "high",
    "high": "high",
    "medium": "medium",
    "low": "low",
    "info": "info",
    "informational": "info",
    "none": "info",
}


def _category_for(f: ScannerFinding) -> str:
    category = str((f.extra or {}).get("category") or "").strip().lower()
    return category or "other"


def _section_key_for_finding(
    f: ScannerFinding,
    *,
    target_kind: str,
) -> tuple[str, str]:
    category = _category_for(f)
    if target_kind == "package" and category in _PACKAGE_OVERRIDES:
        return _PACKAGE_OVERRIDES[category]
    if target_kind != "package" and (
        category.startswith("mcp-") or category == "hidden-config"
    ):
        # MCP findings in skill scans have no skill-level MCP section.
        return ("execution", "dynamic_or_shell_execution")
    return _CATEGORY_TO_CHECK.get(category, _FALLBACK)


def _severity_to_skillhub(agentos_severity: str) -> str:
    normalized = str(agentos_severity or "").strip().lower()
    mapped = _SEVERITY_MAP.get(normalized)
    if mapped is None:
        logger.warning("Unknown agentos severity %r; treating as high", agentos_severity)
        return "high"
    return mapped


def _confidence_to_skillhub(confidence: float) -> str:
    if confidence >= 0.7:
        return "high"
    if confidence >= 0.4:
        return "medium"
    return "low"


def _gate_recommendation_for(severity: str) -> str:
    if severity == "high":
        return "block"
    if severity == "medium":
        return "attention"
    return "info"


_EVIDENCE_FIELDS: tuple[str, ...] = (
    "source_type",
    "scanner_name",
    "scanner_rule_id",
    "file_path",
    "line_number",
    "text",
    "confidence_raw",
)


def _build_evidence(
    f: ScannerFinding,
    source_type: str,
) -> list[dict[str, Any]]:
    location: dict[str, Any] = {}
    if f.file_path is not None:
        location["file"] = f.file_path
    if f.line_number is not None:
        location["line"] = f.line_number

    primary: dict[str, Any] = {
        "evidence_type": source_type,
        "location": location,
    }
    if f.evidence is not None:
        primary["text"] = f.evidence

    evidence: list[dict[str, Any]] = [primary]
    extra = f.extra or {}
    supp = {key: extra[key] for key in _EVIDENCE_FIELDS if key in extra}
    supp["finding_id"] = f.finding_id
    if "rule_id" in extra:
        supp["rule_id"] = extra["rule_id"]
    if supp:
        evidence.append({"evidence_type": "scanner_meta", "data": supp})
    return evidence


def map_finding_to_review_draft(
    f: ScannerFinding,
    *,
    source_type: str = "scanner",
) -> ReviewFindingDraft:
    """Convert one scanner finding into a skillhub review draft."""
    rule_id = str((f.extra or {}).get("rule_id") or f.finding_id or "")
    target_kind = str((f.extra or {}).get("target_kind") or "skill")
    section_key, check_id = _section_key_for_finding(f, target_kind=target_kind)
    severity = _severity_to_skillhub(f.severity)
    confidence = _confidence_to_skillhub(f.confidence)
    try:
        check = (
            get_package_review_check(check_id)
            if target_kind == "package"
            else get_review_check(check_id)
        )
    except KeyError:
        logger.error(
            "unknown review check %s for rule %s (target_kind=%s)",
            check_id,
            rule_id,
            target_kind,
        )
        check = None

    return ReviewFindingDraft(
        source_type=cast(SourceType, source_type),
        section_key=cast(SectionKey, section_key),
        check_id=check_id,
        severity=cast(Severity, severity),
        confidence=cast(Confidence, confidence),
        category=f.extra.get("category") or "agentos" if f.extra else "agentos",
        capability=rule_id,
        title=(check or {}).get("name") or f.title,
        description=f.description,
        recommendation=(check or {}).get("recommendation") or "",
        gate_recommendation=cast(GateRecommendation, _gate_recommendation_for(severity)),
        evidence=_build_evidence(f, source_type),
        finding_id=f.finding_id,
    )


def map_findings_to_review_drafts(
    findings: list[ScannerFinding],
    *,
    source_type: str = "scanner",
) -> list[ReviewFindingDraft]:
    """Convert all findings; any failure aborts the batch (fail closed)."""
    drafts: list[ReviewFindingDraft] = []
    for f in findings:
        try:
            drafts.append(map_finding_to_review_draft(f, source_type=source_type))
        except Exception as exc:
            raise ValueError(
                f"failed to map scanner finding {f.finding_id}: {exc}"
            ) from exc
    return drafts
