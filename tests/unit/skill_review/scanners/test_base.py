from __future__ import annotations

from dataclasses import dataclass, fields
from pathlib import Path


from plugins_market.services.skill_review_scanners.base import (
    ScannerContext,
    ScannerFinding,
    ScannerResult,
    SecurityScanner,
)
from skill_review.domain.types import ReviewFindingDraft


class TestDataClasses:
    """Verify all data classes can be created with required fields."""

    @staticmethod
    def test_scanner_context_creation() -> None:
        ctx = ScannerContext(
            skill_dir=Path("/tmp/skill"),
        )
        assert ctx.skill_dir == Path("/tmp/skill")
        field_names = {f.name for f in fields(ScannerContext)}
        assert field_names == {
            "skill_dir",
            "target_kind",
            "archive_path",
        }

    @staticmethod
    def test_scanner_context_target_kind_defaults_to_skill() -> None:
        ctx = ScannerContext(
            skill_dir=Path("/tmp/skill"),
        )
        assert ctx.target_kind == "skill"

    @staticmethod
    def test_scanner_context_target_kind_is_optional() -> None:
        ctx = ScannerContext(
            skill_dir=Path("/tmp/pkg"),
            target_kind="package",
        )
        assert ctx.target_kind == "package"

    @staticmethod
    def test_scanner_context_repr() -> None:
        ctx = ScannerContext(
            skill_dir=Path("/tmp/skill"),
        )
        assert "ScannerContext" in repr(ctx)

    @staticmethod
    def test_scanner_finding_creation() -> None:
        finding = ScannerFinding(
            finding_id="f-001",
            severity="high",
            confidence=0.95,
            file_path="src/main.py",
            line_number=42,
            evidence="Found suspicious code",
            title="Suspicious import",
            description="Detected import of os.system",
        )
        assert finding.finding_id == "f-001"
        assert finding.severity == "high"
        assert finding.confidence == 0.95
        assert finding.file_path == "src/main.py"
        assert finding.line_number == 42
        assert finding.evidence == "Found suspicious code"
        assert finding.title == "Suspicious import"
        assert finding.description == "Detected import of os.system"
        # Default extra is empty dict
        assert finding.extra == {}
        # Verify all fields
        field_names = {f.name for f in fields(ScannerFinding)}
        assert field_names == {
            "finding_id",
            "severity",
            "confidence",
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
            confidence=0.5,
            file_path=None,
            line_number=None,
            evidence=None,
            title="Info only",
            description="Low priority issue",
            extra={"source": "test", "cve": "CVE-1234"},
        )
        assert finding.extra == {"source": "test", "cve": "CVE-1234"}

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
        assert result.metadata == {}
        assert result.error is None
        assert result.error_type is None
        field_names = {f.name for f in fields(ScannerResult)}
        assert field_names == {
            "scanner_name",
            "success",
            "findings",
            "metadata",
            "error",
            "error_type",
        }

    @staticmethod
    def test_scanner_result_with_findings() -> None:
        finding = ScannerFinding(
            finding_id="f-001",
            severity="critical",
            confidence=0.99,
            file_path="/tmp/test.py",
            line_number=10,
            evidence="test",
            title="Critical issue",
            description="Remote code execution",
        )
        result = ScannerResult(
            scanner_name="deep-scanner",
            success=True,
            findings=[finding],
            metadata={"version": "1.0"},
            error=None,
            error_type=None,
        )
        assert len(result.findings) == 1
        assert result.findings[0].finding_id == "f-001"
        assert result.metadata == {"version": "1.0"}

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


class TestSecurityScannerProtocol:
    """Verify SecurityScanner Protocol can be implemented."""

    def test_dataclass_implements_protocol(self) -> None:
        """A dataclass satisfying the Protocol shape should be a valid implementation."""

        @dataclass
        class FakeScanner:
            name: str = "fake"
            display_name: str = "Fake Scanner"
            source_type: str = "scanner"

            @staticmethod
            def is_available() -> bool:
                return True

            async def scan(self, context: ScannerContext) -> ScannerResult:
                return ScannerResult(
                    scanner_name=self.name,
                    success=True,
                    findings=[],
                    )

            def map_finding_to_review_draft(self, finding: ScannerFinding) -> ReviewFindingDraft:
                return ReviewFindingDraft(
                    source_type=self.source_type,
                    section_key="authorization",
                    check_id="scanner.fake",
                    severity="medium",
                    confidence="medium",
                    category="security",
                    capability="fake_scanner",
                    title=finding.title,
                    description=finding.description,
                    recommendation="",
                    gate_recommendation="info",
                    evidence=[],
                )

        scanner: SecurityScanner = FakeScanner()
        # Verify structural compatibility — all required Protocol attributes exist
        required_attrs = ["name", "display_name", "source_type", "is_available", "scan", "map_finding_to_review_draft"]
        for attr in required_attrs:
            assert hasattr(scanner, attr), f"FakeScanner missing Protocol attribute: {attr}"
        assert scanner.name == "fake"
        assert scanner.display_name == "Fake Scanner"
        assert scanner.source_type == "scanner"
        assert scanner.is_available() is True

    def test_protocol_structural_typing(self) -> None:
        """Verify that an object without required methods is NOT a SecurityScanner."""
        # This is a negative test — an object missing required attrs should not
        # pass isinstance checks for the Protocol at runtime if it lacks methods,
        # but Protocols with @property use structural subtyping at type-check time.
        # At runtime, isinstance() works with @runtime_checkable; our Protocol
        # does NOT use @runtime_checkable, so isinstance won't be reliable.
        # Instead, we verify that a complete implementation passes and that
        # a minimal checker catches missing methods via hasattr.

        class IncompleteScanner:
            name: str = "incomplete"

        incomplete = IncompleteScanner()
        # Without @runtime_checkable, isinstance raises TypeError on Protocol.
        # Verify structural incompatibility via hasattr instead.

        @dataclass
        class CompleteScanner:
            name: str = "complete"
            display_name: str = "Complete Scanner"
            source_type: str = "rule"

            @staticmethod
            def is_available() -> bool:
                return False

            async def scan(self, context: ScannerContext) -> ScannerResult:
                return ScannerResult(
                    scanner_name=self.name,
                    success=False,
                    findings=[],
                    )

            def map_finding_to_review_draft(self, finding: ScannerFinding) -> ReviewFindingDraft:
                return ReviewFindingDraft(
                    source_type=self.source_type,
                    section_key="authorization",
                    check_id="scanner.complete",
                    severity="low",
                    confidence="low",
                    category="security",
                    capability="complete_scanner",
                    title=finding.title,
                    description=finding.description,
                    recommendation="",
                    gate_recommendation="info",
                    evidence=[],
                )

        # Verify the complete scanner has all Protocol methods
        complete = CompleteScanner()
        required_attrs = ["name", "display_name", "source_type", "is_available", "scan", "map_finding_to_review_draft"]
        for attr in required_attrs:
            assert hasattr(complete, attr), f"Missing attribute: {attr}"
        # Verify the incomplete scanner is missing attributes
        missing = [attr for attr in required_attrs if not hasattr(incomplete, attr)]
        assert len(missing) >= 4, "IncompleteScanner should be missing most Protocol attributes"

    @staticmethod
    def test_protocol_method_signatures() -> None:
        """Verify the Protocol's async method is indeed async."""
        import inspect

        assert inspect.iscoroutinefunction(SecurityScanner.scan), "scan() must be async"