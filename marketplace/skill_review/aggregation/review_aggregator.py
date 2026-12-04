from __future__ import annotations

import copy
import time
from typing import Any

from skill_review.domain.check_catalog import (
    list_package_review_sections,
    list_review_sections,
)
from skill_review.domain.types import ReviewFindingDraft

FINDING_PENALTY = {"high": 25, "medium": 12, "low": 4, "info": 1}


def aggregate_review_result(
    findings: list[ReviewFindingDraft],
    *,
    only_sections_with_findings: bool = False,
    catalog: str = "skill",
) -> dict[str, Any]:
    section_defs = (
        list_package_review_sections()
        if catalog == "package"
        else list_review_sections()
    )
    section_definitions = {section["key"]: section for section in section_defs}
    sections = [_build_section(section, findings) for section in section_defs]
    matched_check_ids = {
        check["check_id"]
        for section in section_defs
        for check in section["checks"]
    }
    unmatched = [f for f in findings if f.check_id not in matched_check_ids]
    if unmatched:
        _append_unmatched_section(sections, unmatched, section_definitions)
    all_findings = _flatten_section_findings(sections)
    overall = (
        "rejected"
        if _has_blocking_finding(all_findings) or _has_failed_section(sections)
        else "approved"
    )
    risk = _derive_risk(all_findings)
    visible_sections = (
        [section for section in sections if section["metrics"]["finding_count"] > 0]
        if only_sections_with_findings
        else sections
    )
    return {
        "review_id": f"rv_{int(time.time() * 1000)}",
        "score": _average_score(sections),
        "overall": overall,
        "risk": risk,
        "conclusion": _build_conclusion(overall, sections),
        "reviewed_at": time.strftime("%Y-%m-%dT%H:%M:%SZ", time.gmtime()),
        "metrics": _build_review_metrics(sections),
        "sections": visible_sections,
    }


def merge_scanner_findings(
    base_result: dict[str, Any],
    findings: list[ReviewFindingDraft],
    *,
    catalog: str = "skill",
) -> dict[str, Any]:
    """Merge scanner findings into an existing review result.

    Keeps checks that failed without producing a finding (for example system
    failures) instead of re-deriving the whole result from normalized findings.
    """
    if not isinstance(base_result, dict):
        return aggregate_review_result(findings, catalog=catalog)
    result = copy.deepcopy(base_result)
    sections = result.get("sections")
    if not isinstance(sections, list) or not sections:
        return aggregate_review_result(findings, catalog=catalog)
    if catalog == "package":
        definitions = list_package_review_sections()
    else:
        definitions = list_review_sections()
    section_definitions = {}
    for section in definitions:
        section_definitions[section["key"]] = section

    unmatched: list[ReviewFindingDraft] = []
    for finding in findings:
        matched = False
        for section in sections:
            if not isinstance(section, dict):
                continue
            for check in section.get("checks") or []:
                if not isinstance(check, dict) or check.get("check_id") != finding.check_id:
                    continue
                check_findings = check.get("findings") or []
                check["findings"] = check_findings
                check_findings.append(
                    _normalize_finding(finding, len(check_findings))
                )
                previous_status = check.get("status")
                status = _derive_check_status(check_findings)
                if previous_status == "failed" and status != "failed":
                    status = "failed"
                check["status"] = status
                check["result_summary"] = _build_check_summary(status, check_findings)
                check["metrics"] = {
                    "finding_count": len(check_findings),
                    "high_risk_finding_count": len(
                        [item for item in check_findings if item["severity"] == "high"]
                    ),
                }
                matched = True
                break
            if matched:
                break
        if not matched:
            unmatched.append(finding)

    if unmatched:
        _append_unmatched_section(sections, unmatched, section_definitions)

    for section in sections:
        if not isinstance(section, dict):
            continue
        checks = section.get("checks") or []
        status = _derive_section_status(checks)
        section["display_status"] = status
        section["gate_status"] = "failed" if status == "failed" else "passed"
        section["metrics"] = _build_section_metrics(checks)
        section["score"] = _score_findings(_flatten_check_findings(checks))
        _refresh_section_summary(section, status, section_definitions)

    all_findings = _flatten_section_findings(sections)
    overall = (
        "rejected"
        if _has_blocking_finding(all_findings) or _has_failed_section(sections)
        else "approved"
    )
    result["sections"] = sections
    result["overall"] = overall
    result["risk"] = _derive_risk(all_findings)
    result["score"] = _average_score(sections)
    result["metrics"] = _build_review_metrics(sections)
    result["conclusion"] = _build_conclusion(overall, sections)
    return result


def _append_unmatched_section(
    sections: list[dict[str, Any]],
    findings: list[ReviewFindingDraft],
    section_definitions: dict[str, dict[str, Any]],
) -> None:
    package_defs = section_definitions
    existing_keys = {section.get("key") for section in sections}
    grouped: dict[str, list[ReviewFindingDraft]] = {}
    remaining: list[ReviewFindingDraft] = []
    for finding in findings:
        definition = package_defs.get(finding.section_key)
        check_ids = {
            check["check_id"] for check in (definition or {}).get("checks", [])
        }
        if (
            definition is not None
            and finding.section_key not in existing_keys
            and finding.check_id in check_ids
        ):
            grouped.setdefault(finding.section_key, []).append(finding)
        else:
            remaining.append(finding)
    for section_key, section_findings in grouped.items():
        sections.append(_build_section(package_defs[section_key], section_findings))
    if not remaining:
        return
    extra = _build_unmatched_section(remaining)
    existing = next(
        (section for section in sections if section.get("key") == extra["key"]),
        None,
    )
    if existing is None:
        sections.append(extra)
        return
    checks = existing.setdefault("checks", [])
    checks.extend(extra["checks"])
    status = _derive_section_status(checks)
    existing["display_status"] = status
    existing["gate_status"] = "failed" if status == "failed" else "passed"
    existing["metrics"] = _build_section_metrics(checks)
    existing["score"] = _score_findings(_flatten_check_findings(checks))
    _refresh_section_summary(existing, status, package_defs)


def _refresh_section_summary(
    section: dict[str, Any],
    status: str,
    definitions: dict[str, dict[str, Any]],
) -> None:
    definition = definitions.get(section.get("key"))
    if definition is not None:
        summary = definition.get(f"{status}_summary")
        if summary:
            section["summary"] = summary
            return
    if section.get("key") == "auditability":
        section["summary"] = "部分扫描结果未能映射到现有检查项。"


def _build_unmatched_section(findings: list[ReviewFindingDraft]) -> dict[str, Any]:
    """Keep findings whose check is absent from the selected catalog visible."""
    normalized = [_normalize_finding(finding, index) for index, finding in enumerate(findings)]
    status = _derive_check_status(normalized)
    check = {
        "check_id": "unmatched_finding",
        "name": "未归类安全发现",
        "target": "扫描器返回的 finding",
        "scope": "找不到对应检查项的扫描结果",
        "status": status,
        "result_summary": f"发现 {len(normalized)} 条未归类安全结果。",
        "recommendation": "请检查扫描器映射并修复对应风险。",
        "metrics": {
            "finding_count": len(normalized),
            "high_risk_finding_count": len(
                [item for item in normalized if item["severity"] == "high"]
            ),
        },
        "findings": normalized,
    }
    metrics = _build_section_metrics([check])
    section_status = _derive_section_status([check])
    return {
        "key": "auditability",
        "title": "审查可审计性",
        "summary": "部分扫描结果未能映射到现有检查项。",
        "recommendation": "请检查扫描器映射并修复对应风险。",
        "display_status": section_status,
        "gate_status": "failed" if section_status == "failed" else "passed",
        "score": _score_findings(normalized),
        "metrics": metrics,
        "checks": [check],
    }


def _build_section(section: dict[str, Any], findings: list[ReviewFindingDraft]) -> dict[str, Any]:
    checks = [_build_check(section, check, findings) for check in section["checks"]]
    metrics = _build_section_metrics(checks)
    status = _derive_section_status(checks)
    return {
        "key": section["key"],
        "title": section["title"],
        "summary": section[f"{status}_summary"],
        "recommendation": section["recommendation"],
        "display_status": status,
        "gate_status": "failed" if status == "failed" else "passed",
        "score": _score_findings(_flatten_check_findings(checks)),
        "metrics": metrics,
        "checks": checks,
    }


def _flatten_section_findings(sections: list[dict[str, Any]]) -> list[dict[str, Any]]:
    findings: list[dict[str, Any]] = []
    for section in sections:
        findings.extend(_flatten_check_findings(section["checks"]))
    return findings


def _flatten_check_findings(checks: list[dict[str, Any]]) -> list[dict[str, Any]]:
    findings: list[dict[str, Any]] = []
    for check in checks:
        findings.extend(check["findings"])
    return findings


def _build_check(
    section: dict[str, Any],
    check: dict[str, str],
    findings: list[ReviewFindingDraft],
) -> dict[str, Any]:
    check_findings = [
        _normalize_finding(finding, index)
        for index, finding in enumerate(findings)
        if finding.check_id == check["check_id"]
    ]
    status = _derive_check_status(check_findings)
    return {
        "check_id": check["check_id"],
        "name": check["name"],
        "target": check["target"],
        "scope": check["scope"],
        "status": status,
        "result_summary": _build_check_summary(status, check_findings),
        "recommendation": check["recommendation"],
        "metrics": {
            "finding_count": len(check_findings),
            "high_risk_finding_count": len([item for item in check_findings if item["severity"] == "high"]),
        },
        "findings": check_findings,
    }


def _normalize_finding(finding: ReviewFindingDraft, index: int) -> dict[str, Any]:
    return {
        "finding_id": finding.finding_id or f"finding-{index + 1}",
        "source_type": finding.source_type,
        "section_key": finding.section_key,
        "check_id": finding.check_id,
        "severity": finding.severity,
        "confidence": finding.confidence,
        "category": finding.category,
        "capability": finding.capability,
        "title": finding.title,
        "description": finding.description,
        "recommendation": finding.recommendation,
        "gate_recommendation": finding.gate_recommendation,
        "evidence": finding.evidence,
    }


def _derive_check_status(findings: list[dict[str, Any]]) -> str:
    if _has_blocking_finding(findings):
        return "failed"
    if any(finding["severity"] in {"medium", "high"} for finding in findings):
        return "attention"
    return "passed"


def _derive_section_status(checks: list[dict[str, Any]]) -> str:
    statuses = {check["status"] for check in checks}
    if "failed" in statuses:
        return "failed"
    if "attention" in statuses:
        return "attention"
    return "passed"


def _has_failed_section(sections: list[dict[str, Any]]) -> bool:
    return any(section.get("display_status") == "failed" for section in sections)


def _has_blocking_finding(findings: list[dict[str, Any]]) -> bool:
    return any(item["gate_recommendation"] == "block" and item["severity"] == "high" for item in findings)


def _build_check_summary(status: str, findings: list[dict[str, Any]]) -> str:
    if not findings:
        return "未发现该检查项下的阻断或关注风险。"
    if status == "failed":
        return f"发现 {len(findings)} 条需要阻断处理的风险。"
    if status == "attention":
        return f"发现 {len(findings)} 条需要关注的风险。"
    return f"已检查，发现 {len(findings)} 条低风险提示，不影响发布。"


def _build_review_metrics(sections: list[dict[str, Any]]) -> dict[str, int]:
    checks = _flatten_section_checks(sections)
    findings = _flatten_check_findings(checks)
    return {
        "section_count": len(sections),
        "check_count": len(checks),
        "failed_check_count": len([check for check in checks if check["status"] == "failed"]),
        "attention_check_count": len([check for check in checks if check["status"] == "attention"]),
        "passed_check_count": len([check for check in checks if check["status"] == "passed"]),
        "finding_count": len(findings),
        "high_risk_finding_count": len([item for item in findings if item["severity"] == "high"]),
    }


def _build_section_metrics(checks: list[dict[str, Any]]) -> dict[str, int]:
    findings = _flatten_check_findings(checks)
    return {
        "check_count": len(checks),
        "failed_check_count": len([check for check in checks if check["status"] == "failed"]),
        "attention_check_count": len([check for check in checks if check["status"] == "attention"]),
        "passed_check_count": len([check for check in checks if check["status"] == "passed"]),
        "finding_count": len(findings),
        "high_risk_finding_count": len([item for item in findings if item["severity"] == "high"]),
    }


def _flatten_section_checks(sections: list[dict[str, Any]]) -> list[dict[str, Any]]:
    checks: list[dict[str, Any]] = []
    for section in sections:
        checks.extend(section["checks"])
    return checks


def _score_findings(findings: list[dict[str, Any]]) -> int:
    penalty = sum(FINDING_PENALTY.get(finding["severity"], 1) for finding in findings)
    return max(0, 100 - penalty)


def _average_score(sections: list[dict[str, Any]]) -> int:
    if not sections:
        return 0
    return round(sum(section["score"] for section in sections) / len(sections))


def _derive_risk(findings: list[dict[str, Any]]) -> str:
    if any(item["severity"] == "high" for item in findings):
        return "high"
    if any(item["severity"] == "medium" for item in findings):
        return "medium"
    return "low"


def _build_conclusion(overall: str, sections: list[dict[str, Any]]) -> str:
    failed_sections = [section["title"] for section in sections if section["display_status"] == "failed"]
    attention_sections = [section["title"] for section in sections if section["display_status"] == "attention"]
    if overall == "rejected":
        return f"审查未通过，请先修复 {'、'.join(failed_sections)} 中的问题后重新提交。"
    if attention_sections:
        return f"审查通过，但 {'、'.join(attention_sections)} 存在需关注项，建议确认。"
    return "审查通过，当前提交可以进入发布流程。"
