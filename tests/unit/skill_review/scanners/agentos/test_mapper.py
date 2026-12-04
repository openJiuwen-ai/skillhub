"""Tests for the category-based agentos mapper."""

from __future__ import annotations

from typing import Any

import pytest

from plugins_market.services.skill_review_scanners.agentos.mapper import (
    _confidence_to_skillhub,
    _gate_recommendation_for,
    _section_key_for_finding,
    _severity_to_skillhub,
    map_finding_to_review_draft,
    map_findings_to_review_drafts,
)
from plugins_market.services.skill_review_scanners.base import ScannerFinding
from skill_review.domain.check_catalog import get_review_check


def _finding(
    *,
    category: str = "shell-injection",
    target_kind: str = "skill",
    rule_id: str = "regex-rce-shell",
    severity: str = "critical",
    confidence: float = 0.95,
) -> ScannerFinding:
    return ScannerFinding(
        finding_id=rule_id,
        severity=severity,
        confidence=confidence,
        file_path="src/main.py",
        line_number=42,
        evidence="subprocess.run(cmd, shell=True)",
        title=rule_id,
        description="RCE via shell=True",
        extra={
            "rule_id": rule_id,
            "category": category,
            "target_kind": target_kind,
        },
    )


class TestScalarMappings:
    @pytest.mark.parametrize(
        ("agentos", "expected"),
        [("critical", "high"), ("high", "high"), ("medium", "medium"),
         ("low", "low"), ("none", "info")],
    )
    def test_severity(self, agentos: str, expected: str) -> None:
        assert _severity_to_skillhub(agentos) == expected

    @staticmethod
    def test_unknown_severity_fails_closed() -> None:
        assert _severity_to_skillhub("unknown") == "high"

    @pytest.mark.parametrize(
        ("confidence", "expected"),
        [(1.0, "high"), (0.7, "high"), (0.69, "medium"),
         (0.4, "medium"), (0.39, "low")],
    )
    def test_confidence(self, confidence: float, expected: str) -> None:
        assert _confidence_to_skillhub(confidence) == expected

    @pytest.mark.parametrize(
        ("severity", "expected"),
        [("high", "block"), ("medium", "attention"), ("low", "info")],
    )
    def test_gate(self, severity: str, expected: str) -> None:
        assert _gate_recommendation_for(severity) == expected


class TestCategoryMapping:
    @pytest.mark.parametrize(
        ("category", "section", "check"),
        [
            ("shell-injection", "execution", "dynamic_or_shell_execution"),
            ("destructive-action", "execution", "destructive_operation"),
            ("secret-leak", "data_asset", "hardcoded_secret_material"),
            ("exfiltration", "execution", "external_network_io"),
            ("privilege-escalation", "execution", "permission_weakening"),
            ("supply-chain-typosquat", "supply_chain", "typosquat_or_impersonation_risk"),
            ("prompt-injection", "instruction", "direct_override_or_jailbreak"),
            ("hidden-instruction", "instruction", "hidden_instruction_carrier"),
            ("mcp-plaintext-credential", "execution", "dynamic_or_shell_execution"),
            ("resource-exhaustion", "execution", "resource_exhaustion_or_dos"),
        ],
    )
    def test_skill_category(self, category: str, section: str, check: str) -> None:
        assert _section_key_for_finding(
            _finding(category=category), target_kind="skill"
        ) == (section, check)

    @staticmethod
    def test_package_filesystem_override() -> None:
        assert _section_key_for_finding(
            _finding(category="filesystem-boundary-violation"),
            target_kind="package",
        ) == ("package_integrity", "archive_safety")

    @staticmethod
    def test_unknown_category_falls_back() -> None:
        assert _section_key_for_finding(
            _finding(category="unknown"), target_kind="skill"
        ) == ("execution", "dynamic_or_shell_execution")


class TestMapFinding:
    @staticmethod
    def test_full_conversion() -> None:
        draft = map_finding_to_review_draft(_finding())
        assert draft.section_key == "execution"
        assert draft.check_id == "dynamic_or_shell_execution"
        assert draft.severity == "high"
        assert draft.confidence == "high"
        assert draft.gate_recommendation == "block"
        assert draft.capability == "regex-rce-shell"
        assert draft.title == get_review_check("dynamic_or_shell_execution")["name"]
        assert draft.recommendation
        assert draft.evidence

    @staticmethod
    def test_batch_mapping() -> None:
        drafts = map_findings_to_review_drafts([_finding(), _finding(rule_id="r2")])
        assert len(drafts) == 2
        assert {d.capability for d in drafts} == {"regex-rce-shell", "r2"}
