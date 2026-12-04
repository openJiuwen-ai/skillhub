from __future__ import annotations

from dataclasses import fields

from plugins_market.services.skill_review_scanners.base import (
    ScannerExecutionError,
    ScannerFinding,
    ScannerResult,
)


class TestDataClasses:
    """Verify the scanner result contracts stay minimal."""

    @staticmethod
    def test_scanner_finding_creation() -> None:
        finding = ScannerFinding(
            finding_id="f-001",
            severity="high",
            file_path="src/main.py",
            line_number=42,
            evidence="Found suspicious code",
            title="Suspicious import",
            description="Detected import of os.system",
        )
        assert finding.finding_id == "f-001"
        assert finding.severity == "high"
        assert finding.file_path == "src/main.py"
        assert finding.line_number == 42
        assert finding.evidence == "Found suspicious code"
        assert finding.title == "Suspicious import"
        assert finding.description == "Detected import of os.system"
        assert finding.extra == {}
        field_names = {f.name for f in fields(ScannerFinding)}
        assert field_names == {
            "finding_id",
            "severity",
            "file_path",
            "line_number",
            "evidence",
            "title",
            "description",
            "extra",
        }

    @staticmethod
    def test_scanner_finding_with_extra() -> None:
        finding = ScannerFinding(
            finding_id="f-002",
            severity="low",
            file_path=None,
            line_number=None,
            evidence=None,
            title="Info only",
            description="Low priority issue",
            extra={"rule_id": "R1", "category": "secret-leak"},
        )
        assert finding.extra == {"rule_id": "R1", "category": "secret-leak"}

    @staticmethod
    def test_scanner_result_creation() -> None:
        result = ScannerResult(
            scanner_name="test-scanner",
            success=True,
            findings=[],
        )
        assert result.scanner_name == "test-scanner"
        assert result.success is True
        assert result.findings == []
        assert result.error is None
        assert result.error_type is None
        field_names = {f.name for f in fields(ScannerResult)}
        assert field_names == {
            "scanner_name",
            "success",
            "findings",
            "error",
            "error_type",
        }

    @staticmethod
    def test_scanner_result_with_findings() -> None:
        finding = ScannerFinding(
            finding_id="f-001",
            severity="critical",
            file_path="/tmp/test.py",
            line_number=10,
            evidence="test",
            title="Critical issue",
            description="Remote code execution",
        )
        result = ScannerResult(
            scanner_name="agentos",
            success=True,
            findings=[finding],
        )
        assert len(result.findings) == 1
        assert result.findings[0].finding_id == "f-001"

    @staticmethod
    def test_scanner_result_with_error() -> None:
        result = ScannerResult(
            scanner_name="broken-scanner",
            success=False,
            findings=[],
            error="Connection refused",
            error_type="connection_error",
        )
        assert result.success is False
        assert result.error == "Connection refused"
        assert result.error_type == "connection_error"


class TestScannerExecutionError:
    @staticmethod
    def test_carries_failures_without_metadata() -> None:
        failures = [{"scanner_name": "agentos", "error": "boom", "error_type": "x"}]
        exc = ScannerExecutionError("blocked", failures=failures)
        assert str(exc) == "blocked"
        assert exc.failures == failures
        assert not hasattr(exc, "metadata")
