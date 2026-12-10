"""Tests for the agentos finding conversion."""

from __future__ import annotations

from types import SimpleNamespace

from plugins_market.services.skill_review_scanners.agentos import (
    finding_to_scanner_finding,
)
from plugins_market.services.skill_review_scanners.base import ScannerFinding

from tests.unit.skill_review.scanners.agentos.conftest import MockFinding


class TestFindingToScannerFinding:
    """Verify agentos risk entry → ScannerFinding conversion."""

    @staticmethod
    def test_basic_conversion(sample_finding: MockFinding) -> None:
        result = finding_to_scanner_finding(sample_finding)

        assert isinstance(result, ScannerFinding)
        assert result.finding_id.startswith("regex-rce-subprocess-shell-true:")
        assert result.severity == "critical"
        assert result.file_path == "src/commands.py"
        assert result.line_number == 42
        assert result.evidence == "subprocess.run(cmd, shell=True)"

    @staticmethod
    def test_rule_id_as_title(sample_finding: MockFinding) -> None:
        result = finding_to_scanner_finding(sample_finding)
        assert result.title == "regex-rce-subprocess-shell-true"

    @staticmethod
    def test_same_rule_id_at_different_locations_gets_distinct_ids() -> None:
        first = finding_to_scanner_finding(
            MockFinding(rule_id="llm-D1", severity="medium", line_number=1)
        )
        second = finding_to_scanner_finding(
            MockFinding(rule_id="llm-D1", severity="medium", line_number=2)
        )

        assert first.finding_id != second.finding_id

    @staticmethod
    def test_description_from_risk_point(sample_finding: MockFinding) -> None:
        result = finding_to_scanner_finding(sample_finding)
        assert result.description == "Executes shell command with unsanitized input"

    @staticmethod
    def test_description_fallback_to_rule_id() -> None:
        f = MockFinding(rule_id="regex-test-rule", severity="low", risk_point="")
        result = finding_to_scanner_finding(f)
        assert result.description == "regex-test-rule"

    @staticmethod
    def test_extra_carries_rule_id_and_category() -> None:
        f = MockFinding(
            rule_id="llm-D7",
            severity="medium",
            category="mcp-plaintext-credential",
        )
        result = finding_to_scanner_finding(f)
        assert result.extra == {
            "rule_id": "llm-D7",
            "category": "mcp-plaintext-credential",
        }

    @staticmethod
    def test_extra_category_defaults_empty() -> None:
        result = finding_to_scanner_finding(MockFinding(rule_id="regex-test"))
        assert result.extra["category"] == ""

    @staticmethod
    def test_evidence_truncated() -> None:
        f = MockFinding(rule_id="regex-long", evidence="x" * 1000)
        result = finding_to_scanner_finding(f)
        assert result.evidence is not None
        assert len(result.evidence) <= 503
        assert result.evidence.endswith("...")

    @staticmethod
    def test_evidence_within_limit_not_truncated() -> None:
        f = MockFinding(rule_id="regex-short", evidence="short evidence")
        result = finding_to_scanner_finding(f)
        assert result.evidence == "short evidence"

    @staticmethod
    def test_none_fields() -> None:
        f = MockFinding(file_path=None, line_number=None, evidence=None)
        result = finding_to_scanner_finding(f)
        assert result.file_path is None
        assert result.line_number is None
        assert result.evidence is None

    @staticmethod
    def test_extra_fields_are_ignored() -> None:
        """Old payloads may still carry stage/verdict; they no longer leak in."""
        f = SimpleNamespace(
            rule_id="llm-D1",
            severity="high",
            confidence=0.9,
            file_path="mcp.json",
            line_number=3,
            evidence="token=secret",
            risk_point="plaintext token",
            category="mcp-plaintext-credential",
            stage="code_validate",
            verdict="agree",
            refers_to=["regex.rce"],
        )

        result = finding_to_scanner_finding(f)

        assert result.extra == {
            "rule_id": "llm-D1",
            "category": "mcp-plaintext-credential",
        }
