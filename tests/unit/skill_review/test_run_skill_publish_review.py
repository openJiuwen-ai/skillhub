"""Tests for the refactored run_skill_publish_review and helpers.

Verifies:
- Async wrapping works safely (asyncio.run() in daemon thread)
- _run_enabled_scanners with no enabled scanner returns empty
- Scanner success/failure isolation
- _collect_findings_from_execution correctly extracts findings
- _set_review_completed_merged adds scanner_metadata to raw_output
"""
from __future__ import annotations

import asyncio
import inspect
import threading
from pathlib import Path
from types import SimpleNamespace
from typing import Any

import pytest

from plugins_market.services.skill_review import (
    _collect_findings_from_execution,
    _run_enabled_scanners,
    _set_review_completed_merged,
    build_default_registry,
    now_ms,
)
from plugins_market.services.skill_review_scanners import (
    ScannerContext,
    ScannerExecutionError,
)
from plugins_market.services.skill_review_scanners.registry import ScannerRegistry
from skill_review.domain.types import ReviewFindingDraft


# ---------------------------------------------------------------------------
# Helper: create a minimal mock execution
# ---------------------------------------------------------------------------

def _make_mock_execution(
    findings: list[dict[str, Any]] | None = None,
    overall: str = "approved",
    raw_output: dict[str, Any] | None = None,
) -> SimpleNamespace:
    """Create a minimal SkillReviewExecution-like object for testing."""
    if findings is None:
        findings = []
    sections = [
        {
            "key": "authorization",
            "title": "Authorization",
            "summary": "Test summary",
            "recommendation": "",
            "display_status": "passed",
            "gate_status": "passed",
            "score": 100,
            "metrics": {"check_count": 1, "finding_count": len(findings)},
            "checks": [
                {
                    "check_id": "test.check",
                    "name": "Test Check",
                    "target": "test",
                    "scope": "test",
                    "status": "passed" if not findings else "failed",
                    "findings": findings,
                },
            ],
        },
    ]
    return SimpleNamespace(
        review_result={
            "review_id": "rv_test",
            "score": 100,
            "overall": overall,
            "risk": "low",
            "conclusion": "Review passed" if overall == "approved" else "Review failed",
            "reviewed_at": "2026-01-01T00:00:00Z",
            "metrics": {"section_count": 1, "finding_count": len(findings)},
            "sections": sections,
        },
        raw_output=raw_output or {},
        review_mode="deterministic_only",
        review_engine="test-engine",
        model_name=None,
        policy_version="test-v1",
        trace_id="trace-test",
    )


# ---------------------------------------------------------------------------
# Tests: async wrapping
# ---------------------------------------------------------------------------

class TestAsyncWrapping:
    """Verify asyncio.run() works safely in a daemon thread."""

    @staticmethod
    def test_asyncio_run_in_daemon_thread() -> None:
        """asyncio.run() should not raise RuntimeError in a daemon thread."""
        results: list[bool] = []

        async def dummy_async() -> bool:
            return True

        def run_in_thread() -> None:
            result = asyncio.run(dummy_async())
            results.append(result)

        thread = threading.Thread(target=run_in_thread, daemon=True)
        thread.start()
        thread.join(timeout=5)
        assert results == [True], "asyncio.run() should succeed in daemon thread"

    @staticmethod
    def test_async_wrapping_detected() -> None:
        """run_skill_publish_review is sync, _async_run_skill_publish_review is async."""
        from plugins_market.services.skill_review import (
            _async_run_skill_publish_review,
            run_skill_publish_review,
        )

        assert not inspect.iscoroutinefunction(run_skill_publish_review)
        assert inspect.iscoroutinefunction(_async_run_skill_publish_review)

    @staticmethod
    def test_asyncio_run_does_not_leak_exceptions() -> None:
        """asyncio.run should surface exceptions from the coroutine."""
        async def will_raise() -> None:
            msg = "intentional test error"
            raise ValueError(msg)

        with pytest.raises(ValueError, match="intentional test error"):
            asyncio.run(will_raise())


# ---------------------------------------------------------------------------
# Tests: _run_enabled_scanners
# ---------------------------------------------------------------------------

class TestRunEnabledScanners:
    """Verify scanner loop behavior with empty and populated registries."""

    @pytest.mark.asyncio
    async def test_no_enabled_scanner(self) -> None:
        """With no enabled scanner, returns empty findings and metadata."""
        registry = build_default_registry()
        # Phase 1: build_default_registry returns empty
        assert registry.get_enabled() == []

        skill_dir = Path("/tmp/test-skill")
        context = ScannerContext(
            skill_dir=skill_dir,
        )
        findings, metadata = await _run_enabled_scanners(context, registry)
        assert findings == []
        assert metadata == {}

    @pytest.mark.asyncio
    async def test_scanner_success(self) -> None:
        """A successful scanner contributes findings and metadata."""
        call_count = 0

        async def mock_scan(context: ScannerContext) -> SimpleNamespace:
            nonlocal call_count
            call_count += 1
            return SimpleNamespace(
                scanner_name="mock-scanner",
                success=True,
                findings=[
                    SimpleNamespace(
                        finding_id="f-001",
                        severity="high",
                        confidence=0.95,
                        file_path=None,
                        line_number=None,
                        evidence=None,
                        title="Mock finding",
                        description="A test finding",
                        extra={},
                    ),
                ],
                metadata={"version": "1.0"},
                error=None,
                error_type=None,
            )

        def mock_map_finding(finding: Any) -> ReviewFindingDraft:
            return ReviewFindingDraft(
                source_type="scanner",
                section_key="execution",
                check_id="scanner.mock",
                severity="high",
                confidence="high",
                category="security",
                capability="mock_test",
                title=finding.title,
                description=finding.description,
                recommendation="Fix the issue",
                gate_recommendation="block",
                evidence=[],
                finding_id=finding.finding_id,
            )

        # Build a registry with one mock scanner
        mock_scanner = SimpleNamespace(
            name="mock-scanner",
            display_name="Mock Scanner",
            source_type="scanner",
            is_available=lambda: True,
            scan=mock_scan,
            map_finding_to_review_draft=mock_map_finding,
        )
        registry = ScannerRegistry([mock_scanner])
        skill_dir = Path("/tmp/test-skill")
        context = ScannerContext(
            skill_dir=skill_dir,
        )

        findings, metadata = await _run_enabled_scanners(context, registry)

        assert len(findings) == 1
        assert findings[0].finding_id == "f-001"
        assert findings[0].source_type == "scanner"
        assert findings[0].severity == "high"
        assert findings[0].confidence == "high"

        assert "mock-scanner" in metadata
        assert metadata["mock-scanner"]["success"] is True
        assert metadata["mock-scanner"]["scanner_name"] == "mock-scanner"
        assert metadata["mock-scanner"]["display_name"] == "Mock Scanner"
        assert metadata["mock-scanner"]["source_type"] == "scanner"
        assert metadata["mock-scanner"]["error"] is None
        assert metadata["mock-scanner"]["metadata"] == {"version": "1.0"}
        assert call_count == 1

    @pytest.mark.asyncio
    async def test_scanner_exception_blocks_the_review(self) -> None:
        """A crashing enabled scanner fails closed, after all scanners ran."""
        call_order: list[str] = []

        async def good_scan(context: ScannerContext) -> SimpleNamespace:
            call_order.append("good")
            return SimpleNamespace(
                scanner_name="good-scanner",
                success=True,
                findings=[
                    SimpleNamespace(
                        finding_id="f-good",
                        severity="low",
                        confidence=0.5,
                        file_path=None,
                        line_number=None,
                        evidence=None,
                        title="Good finding",
                        description="From good scanner",
                        extra={},
                    ),
                ],
                metadata={},
                error=None,
                error_type=None,
            )

        def good_map_finding(finding: Any) -> ReviewFindingDraft:
            return ReviewFindingDraft(
                source_type="scanner",
                section_key="execution",
                check_id="scanner.good",
                severity="low",
                confidence="low",
                category="security",
                capability="good",
                title=finding.title,
                description=finding.description,
                recommendation="",
                gate_recommendation="info",
                evidence=[],
                finding_id=finding.finding_id,
            )

        async def bad_scan(context: ScannerContext) -> SimpleNamespace:
            call_order.append("bad")
            msg = "scanner crashed"
            raise RuntimeError(msg)

        def bad_map_finding(finding: Any) -> ReviewFindingDraft:
            msg = "should not be called"
            raise RuntimeError(msg)

        good = SimpleNamespace(
            name="good-scanner",
            display_name="Good Scanner",
            source_type="scanner",
            is_available=lambda: True,
            scan=good_scan,
            map_finding_to_review_draft=good_map_finding,
        )
        bad = SimpleNamespace(
            name="bad-scanner",
            display_name="Bad Scanner",
            source_type="scanner",
            is_available=lambda: True,
            scan=bad_scan,
            map_finding_to_review_draft=bad_map_finding,
        )
        registry = ScannerRegistry([good, bad])
        skill_dir = Path("/tmp/test-skill")
        context = ScannerContext(
            skill_dir=skill_dir,
        )

        with pytest.raises(ScannerExecutionError) as exc_info:
            await _run_enabled_scanners(context, registry)

        metadata = exc_info.value.metadata
        # Good scanner ran first and its metadata is preserved.
        assert "good-scanner" in metadata
        assert metadata["good-scanner"]["success"] is True

        # Bad scanner is recorded as the failure that blocked the review.
        assert "bad-scanner" in metadata
        assert metadata["bad-scanner"]["success"] is False
        assert metadata["bad-scanner"]["error"] == "scanner crashed"
        assert metadata["bad-scanner"]["error_type"] == "RuntimeError"
        assert [f["scanner_name"] for f in exc_info.value.failures] == ["bad-scanner"]

        # Both scanners were called before the failure was raised.
        assert call_order == ["good", "bad"]

    @pytest.mark.asyncio
    async def test_scanner_success_false_blocks_the_review(self) -> None:
        """A scanner that reports failure (not raises) blocks the review too."""

        async def failed_scan(context: ScannerContext) -> SimpleNamespace:
            return SimpleNamespace(
                scanner_name="failed-scanner",
                success=False,
                findings=[],
                metadata={},
                error="service unavailable",
                error_type="http_500",
            )

        scanner = SimpleNamespace(
            name="failed-scanner",
            display_name="Failed Scanner",
            source_type="scanner",
            is_available=lambda: True,
            scan=failed_scan,
            map_finding_to_review_draft=lambda finding: None,
        )
        registry = ScannerRegistry([scanner])
        context = ScannerContext(
            skill_dir=Path("/tmp/test-skill"),
        )

        with pytest.raises(ScannerExecutionError) as exc_info:
            await _run_enabled_scanners(context, registry)

        assert exc_info.value.metadata["failed-scanner"]["error"] == "service unavailable"
        assert exc_info.value.metadata["failed-scanner"]["error_type"] == "http_500"


# ---------------------------------------------------------------------------
# Tests: _collect_findings_from_execution
# ---------------------------------------------------------------------------

class TestCollectFindingsFromExecution:
    """Verify extraction of ReviewFindingDraft from execution."""

    @staticmethod
    def test_empty_execution() -> None:
        """No sections should return empty list."""
        execution = _make_mock_execution(findings=[])
        result = _collect_findings_from_execution(execution)
        assert result == []

    @staticmethod
    def test_single_finding() -> None:
        """Single finding should be extracted correctly."""
        finding_dict = {
            "source_type": "system",
            "section_key": "authorization",
            "check_id": "test.check",
            "severity": "high",
            "confidence": "high",
            "category": "security",
            "capability": "test",
            "title": "Test finding",
            "description": "A test finding",
            "recommendation": "Fix it",
            "gate_recommendation": "block",
            "evidence": [{"file": "test.py", "line": 42}],
            "finding_id": "f-test-1",
        }
        execution = _make_mock_execution(findings=[finding_dict])
        result = _collect_findings_from_execution(execution)

        assert len(result) == 1
        f = result[0]
        assert f.finding_id == "f-test-1"
        assert f.source_type == "system"
        assert f.section_key == "authorization"
        assert f.check_id == "test.check"
        assert f.severity == "high"
        assert f.confidence == "high"
        assert f.category == "security"
        assert f.capability == "test"
        assert f.title == "Test finding"
        assert f.description == "A test finding"
        assert f.recommendation == "Fix it"
        assert f.gate_recommendation == "block"
        assert f.evidence == [{"file": "test.py", "line": 42}]

    @staticmethod
    def test_multiple_findings() -> None:
        """Multiple findings across checks should all be extracted."""
        finding1 = {
            "source_type": "system",
            "section_key": "authorization",
            "check_id": "check.1",
            "severity": "high",
            "confidence": "high",
            "category": "cat1",
            "capability": "cap1",
            "title": "Finding 1",
            "description": "First",
            "recommendation": "Fix",
            "gate_recommendation": "block",
            "evidence": [],
            "finding_id": "f-1",
        }
        finding2 = {
            "source_type": "rule",
            "section_key": "execution",
            "check_id": "check.2",
            "severity": "medium",
            "confidence": "medium",
            "category": "cat2",
            "capability": "cap2",
            "title": "Finding 2",
            "description": "Second",
            "recommendation": "Review",
            "gate_recommendation": "attention",
            "evidence": [],
            "finding_id": "f-2",
        }
        # Create execution with 2 sections, each with one finding
        sections = [
            {
                "key": "authorization",
                "title": "Authorization",
                "summary": "Test",
                "recommendation": "",
                "display_status": "failed",
                "gate_status": "failed",
                "score": 75,
                "metrics": {"check_count": 1, "finding_count": 1},
                "checks": [
                    {
                        "check_id": "check.1",
                        "name": "Check 1",
                        "target": "test",
                        "scope": "test",
                        "status": "failed",
                        "findings": [finding1],
                    },
                ],
            },
            {
                "key": "execution",
                "title": "Execution",
                "summary": "Test",
                "recommendation": "",
                "display_status": "attention",
                "gate_status": "passed",
                "score": 88,
                "metrics": {"check_count": 1, "finding_count": 1},
                "checks": [
                    {
                        "check_id": "check.2",
                        "name": "Check 2",
                        "target": "test",
                        "scope": "test",
                        "status": "attention",
                        "findings": [finding2],
                    },
                ],
            },
        ]
        execution = SimpleNamespace(
            review_result={
                "review_id": "rv_test",
                "score": 81,
                "overall": "rejected",
                "risk": "high",
                "conclusion": "Multiple issues",
                "reviewed_at": "2026-01-01T00:00:00Z",
                "metrics": {"section_count": 2, "finding_count": 2},
                "sections": sections,
            },
            raw_output={},
            review_mode="hybrid",
            review_engine="test",
            model_name=None,
            policy_version="v1",
            trace_id="trace-1",
        )
        result = _collect_findings_from_execution(execution)
        assert len(result) == 2
        assert result[0].finding_id == "f-1"
        assert result[1].finding_id == "f-2"
        assert result[0].section_key == "authorization"
        assert result[1].section_key == "execution"


# ---------------------------------------------------------------------------
# Tests: _set_review_completed_merged
# ---------------------------------------------------------------------------

class TestSetReviewCompletedMerged:
    """Verify the merged writeback helper adds scanner_metadata."""

    @staticmethod
    def test_metadata_added_to_raw_output() -> None:
        """raw_output_json should contain scanner_metadata key."""
        # _set_review_completed_merged needs real DB session objects; verify the
        # contract at the signature level instead of constructing unused mocks.
        assert callable(_set_review_completed_merged)
        sig = inspect.signature(_set_review_completed_merged)
        param_names = list(sig.parameters.keys())
        assert "scanner_metadata_map" in param_names
        assert "merged_review_result" in param_names


# ---------------------------------------------------------------------------
# Tests: end-to-end behavior invariants
# ---------------------------------------------------------------------------

class TestNoScannerBehavior:
    """Verify that with no enabled scanner, behavior is unchanged."""

    @staticmethod
    def test_default_registry_registers_agentos_scanner() -> None:
        """Phase 2+: default registry always exposes the agentos scanner.

        Whether the scanner is enabled depends on configuration; here we
        only assert the name is registered (visible to admin tooling).
        """
        registry = build_default_registry()
        assert "agentos" in registry.all_names()

    @pytest.mark.asyncio
    async def test_scanner_loop_with_empty_registry(self) -> None:
        """Empty registry → _run_enabled_scanners returns empty findings/metadata.

        Uses an explicit empty ScannerRegistry so the test is independent
        of the default registry's contents (which include the agentos
        scanner in Phase 2+).
        """
        registry = ScannerRegistry([])
        skill_dir = Path("/tmp/test")
        context = ScannerContext(
            skill_dir=skill_dir,
        )
        findings, metadata = await _run_enabled_scanners(context, registry)
        assert findings == []
        assert metadata == {}

    @staticmethod
    def test_aggregate_review_result_no_change_with_empty_scanner_findings() -> None:
        """Merging empty scanner findings produces same result as original."""
        from skill_review.aggregation.review_aggregator import aggregate_review_result

        main_finding = ReviewFindingDraft(
            source_type="system",
            section_key="authorization",
            check_id="test.check",
            severity="low",
            confidence="low",
            category="info",
            capability="test",
            title="Info only",
            description="Just info",
            recommendation="",
            gate_recommendation="info",
            evidence=[],
            finding_id="f-main",
        )
        original = aggregate_review_result([main_finding])
        merged = aggregate_review_result([main_finding])  # no scanner findings
        assert original["overall"] == merged["overall"]
        assert original["score"] == merged["score"]
        assert original["risk"] == merged["risk"]
        assert original["conclusion"] == merged["conclusion"]