"""Tests for the agentos adapter module.

Covers:
- ``finding_to_scanner_finding`` — agentos Finding → ScannerFinding
- ``scan_result_to_metadata`` — agentos ScanResult → metadata dict
"""

from __future__ import annotations

from types import SimpleNamespace

from plugins_market.services.skill_review_scanners.agentos.adapter import (
    finding_to_scanner_finding,
    scan_result_to_metadata,
)
from plugins_market.services.skill_review_scanners.base import ScannerFinding

# We import from conftest directly for the type stubs
from tests.unit.skill_review.scanners.agentos.conftest import (
    MockAuditEvent,
    MockFinding,
    MockScanResult,
)


# ═══════════════════════════════════════════════════════════════════════════
# finding_to_scanner_finding
# ═══════════════════════════════════════════════════════════════════════════


class TestFindingToScannerFinding:
    """Verify agentos Finding → ScannerFinding conversion."""

    @staticmethod
    def test_basic_conversion(sample_finding: MockFinding) -> None:
        result = finding_to_scanner_finding(sample_finding)

        assert isinstance(result, ScannerFinding)
        assert result.finding_id.startswith("regex-rce-subprocess-shell-true:")
        assert len(result.finding_id) > len("regex-rce-subprocess-shell-true")
        assert result.severity == "critical"  # passed through as-is
        assert result.confidence == 0.95
        assert result.file_path == "src/commands.py"
        assert result.line_number == 42
        assert result.evidence == "subprocess.run(cmd, shell=True)"

    @staticmethod
    def test_rule_id_as_title_and_unique_finding_id(sample_finding: MockFinding) -> None:
        result = finding_to_scanner_finding(sample_finding)
        assert result.title == "regex-rce-subprocess-shell-true"
        assert result.finding_id.startswith("regex-rce-subprocess-shell-true:")

    @staticmethod
    def test_same_rule_id_at_different_locations_gets_distinct_ids() -> None:
        first = finding_to_scanner_finding(
            MockFinding(rule_id="llm-D1", severity="medium", confidence=0.8, line_number=1)
        )
        second = finding_to_scanner_finding(
            MockFinding(rule_id="llm-D1", severity="medium", confidence=0.8, line_number=2)
        )

        assert first.finding_id != second.finding_id

    @staticmethod
    def test_description_from_risk_point(sample_finding: MockFinding) -> None:
        result = finding_to_scanner_finding(sample_finding)
        assert result.description == "Executes shell command with unsanitized input"

    @staticmethod
    def test_description_fallback_to_rule_id() -> None:
        f = MockFinding(
            rule_id="regex-test-rule",
            severity="low",
            confidence=0.5,
            risk_point="",  # empty risk_point → fallback
        )
        result = finding_to_scanner_finding(f)
        assert result.description == "regex-test-rule"

    @staticmethod
    def test_extra_contains_rule_id_and_stage(sample_finding: MockFinding) -> None:
        result = finding_to_scanner_finding(sample_finding)
        assert result.extra["rule_id"] == "regex-rce-subprocess-shell-true"
        assert result.extra["stage"] == "regex_code"

    @staticmethod
    def test_extra_preserves_scanner_category() -> None:
        f = MockFinding(
            rule_id="llm-D7",
            severity="medium",
            confidence=0.8,
            category="mcp-plaintext-credential",
        )
        result = finding_to_scanner_finding(f)
        assert result.extra["category"] == "mcp-plaintext-credential"

    @staticmethod
    def test_extra_contains_refers_to_as_string() -> None:
        f = MockFinding(
            rule_id="validator-test",
            severity="medium",
            confidence=0.8,
            refers_to=("regex-rule-1", "regex-rule-2"),
        )
        result = finding_to_scanner_finding(f)
        assert result.extra["refers_to"] == "regex-rule-1,regex-rule-2"

    @staticmethod
    def test_extra_verdict_present() -> None:
        f = MockFinding(
            rule_id="code_validate.disagree",
            severity="none",
            confidence=0.9,
            verdict="disagree",
        )
        result = finding_to_scanner_finding(f)
        assert result.extra.get("verdict") == "disagree"

    @staticmethod
    def test_extra_verdict_absent() -> None:
        f = MockFinding(
            rule_id="regex-test",
            severity="high",
            confidence=1.0,
            verdict=None,
        )
        result = finding_to_scanner_finding(f)
        assert "verdict" not in result.extra

    @staticmethod
    def test_evidence_truncated() -> None:
        """Evidence longer than 500 characters should be truncated."""
        long_evidence = "x" * 1000
        f = MockFinding(
            rule_id="regex-long-evidence",
            severity="low",
            confidence=0.5,
            evidence=long_evidence,
        )
        result = finding_to_scanner_finding(f)
        assert result.evidence is not None
        assert len(result.evidence) <= 503  # 500 chars + "..."
        assert result.evidence.endswith("...")

    @staticmethod
    def test_evidence_within_limit_not_truncated() -> None:
        evidence = "short evidence"
        f = MockFinding(
            rule_id="regex-short",
            severity="low",
            confidence=0.5,
            evidence=evidence,
        )
        result = finding_to_scanner_finding(f)
        assert result.evidence == evidence

    @staticmethod
    def test_none_fields() -> None:
        """Finding with None file_path/line_number/evidence should not crash."""
        f = MockFinding(
            rule_id="regex-test",
            severity="low",
            confidence=0.5,
            file_path=None,
            line_number=None,
            evidence=None,
        )
        result = finding_to_scanner_finding(f)
        assert result.file_path is None
        assert result.line_number is None
        assert result.evidence is None

    @staticmethod
    def test_refers_to_empty_tuple() -> None:
        f = MockFinding(
            rule_id="regex-test",
            severity="low",
            confidence=0.5,
            refers_to=(),
        )
        result = finding_to_scanner_finding(f)
        assert result.extra["refers_to"] == ""


# ═══════════════════════════════════════════════════════════════════════════
# scan_result_to_metadata
# ═══════════════════════════════════════════════════════════════════════════


class TestScanResultToMetadata:
    """Verify agentos ScanResult → metadata dict conversion."""

    @staticmethod
    def test_basic_metadata(sample_scan_result: MockScanResult) -> None:
        meta = scan_result_to_metadata(sample_scan_result)

        assert meta["skill_dir"] == "/tmp/test-skill"
        assert meta["dir_hash"] == "abc123"
        assert meta["overall_risk_level"] == "critical"
        assert meta["overall_confidence"] == 0.95
        assert meta["flow_used"] == "default"
        assert meta["stage_durations"] == {"regex_code": 0.5, "summary": 0.1}
        assert meta["stage_backends"] == {}

    @staticmethod
    def test_metadata_carries_the_target_kind(
        sample_scan_result: MockScanResult
    ) -> None:
        sample_scan_result.target_kind = "package"
        meta = scan_result_to_metadata(sample_scan_result)
        assert meta["target_kind"] == "package"

    @staticmethod
    def test_metadata_target_kind_is_empty_for_an_older_result() -> None:
        """A result without the field still converts."""

        class _ResultWithoutKind:
            skill_dir = "/tmp/test"
            dir_hash = "abc"
            overall_risk_level = "none"
            overall_confidence = 0.0
            flow_used = "default"
            stage_durations: dict = {}
            stage_backends: dict = {}

        meta = scan_result_to_metadata(_ResultWithoutKind())
        assert meta["target_kind"] == ""

    @staticmethod
    def test_metadata_tolerates_missing_optional_fields() -> None:
        """A minimal/older result must not break metadata conversion."""
        meta = scan_result_to_metadata(SimpleNamespace(target_kind="package"))
        assert meta["skill_dir"] == ""
        assert meta["overall_confidence"] == 0
        assert meta["stage_durations"] == {}
        assert meta["stage_backends"] == {}

    @staticmethod
    def test_metadata_does_not_include_risks() -> None:
        """Findings should NOT be in metadata; they go through ScannerFinding."""
        result = MockScanResult(
            skill_dir="/tmp/test",
            dir_hash="abc",
            risks=[MockFinding(rule_id="test", severity="high", confidence=0.9)],
            overall_risk_level="high",
            overall_confidence=0.9,
            audit_log=[MockAuditEvent(
                timestamp=1.0, event_type="test",
                scan_id="s1", skill_dir_hash="abc",
            )],
            stage_durations={},
            flow_used="default",
        )
        meta = scan_result_to_metadata(result)
        assert "risks" not in meta
        assert "audit_log" not in meta

    @staticmethod
    def test_stage_backends_preserved() -> None:
        result = MockScanResult(
            skill_dir="/tmp/test",
            dir_hash="def456",
            risks=[],
            overall_risk_level="none",
            overall_confidence=0.0,
            audit_log=[],
            stage_durations={},
            flow_used="default",
            stage_backends={"semgrep": "opengrep"},
        )
        meta = scan_result_to_metadata(result)
        assert meta["stage_backends"] == {"semgrep": "opengrep"}


class TestPublicScannerPayload:
    """The public scanner JSON omits flow-only fields."""

    @staticmethod
    def test_missing_stage_fields_default_cleanly() -> None:
        f = SimpleNamespace(
            rule_id="llm-D1",
            severity="high",
            confidence=0.9,
            file_path="mcp.json",
            line_number=3,
            evidence="token=secret",
            risk_point="plaintext token",
            category="mcp-plaintext-credential",
        )

        result = finding_to_scanner_finding(f)

        assert result.extra["stage"] == ""
        assert result.extra["refers_to"] == ""
        assert result.extra["category"] == "mcp-plaintext-credential"
        assert "verdict" not in result.extra

    @staticmethod
    def test_internal_layer_is_used_when_present() -> None:
        f = SimpleNamespace(
            rule_id="regex.rce",
            severity="high",
            confidence=0.9,
            file_path="a.py",
            line_number=1,
            evidence="x",
            risk_point="rce",
            category="execution",
            internal={
                "stage": "code_validate",
                "refers_to": ["regex.rce"],
                "verdict": "agree",
            },
        )

        result = finding_to_scanner_finding(f)

        assert result.extra["stage"] == "code_validate"
        assert result.extra["refers_to"] == "regex.rce"
        assert result.extra["verdict"] == "agree"
