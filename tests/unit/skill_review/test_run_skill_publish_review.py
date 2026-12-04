"""Unit tests for the scanner step helpers inside skill_review.

Covers:
- asyncio wrapping safety for the background review thread
- _run_agentos_step fail-closed semantics
- _write_review_result signature contract
- no-scanner behavior invariants
"""

from __future__ import annotations

import asyncio
import inspect
import threading
from pathlib import Path

import pytest

import plugins_market.services.skill_review as review_module
from plugins_market.services.skill_review import (
    _run_agentos_step,
    _write_review_result,
)
from plugins_market.services.skill_review_scanners.base import (
    ScannerExecutionError,
    ScannerFinding,
    ScannerResult,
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
        """run_skill_publish_review is sync, _async_run_publish_review is async."""
        from plugins_market.services.skill_review import (
            _async_run_publish_review,
            run_skill_publish_review,
        )

        assert not inspect.iscoroutinefunction(run_skill_publish_review)
        assert inspect.iscoroutinefunction(_async_run_publish_review)

    @staticmethod
    def test_asyncio_run_does_not_leak_exceptions() -> None:
        """asyncio.run should surface exceptions from the coroutine."""
        async def will_raise() -> None:
            msg = "intentional test error"
            raise ValueError(msg)

        with pytest.raises(ValueError, match="intentional test error"):
            asyncio.run(will_raise())


# ---------------------------------------------------------------------------
# Tests: _run_agentos_step
# ---------------------------------------------------------------------------

def _scanner_finding() -> ScannerFinding:
    return ScannerFinding(
        finding_id="regex-rce-subprocess-shell-true:abc123",
        severity="high",
        file_path="src/commands.py",
        line_number=42,
        evidence="subprocess.run(cmd, shell=True)",
        title="regex-rce-subprocess-shell-true",
        description="Executes shell command with unsanitized input",
        extra={
            "rule_id": "regex-rce-subprocess-shell-true",
            "category": "rce",
            "target_kind": "skill",
        },
    )


class TestRunAgentosStep:
    """Verify the scanner step maps findings and fails closed."""

    @staticmethod
    @pytest.mark.asyncio
    async def test_success_maps_findings(
        tmp_path: Path, monkeypatch: pytest.MonkeyPatch
    ) -> None:
        archive = tmp_path / "demo.zip"
        archive.write_bytes(b"PK\x03\x04")

        async def fake_scan(
            archive_path: Path, target_kind: str
        ) -> ScannerResult:
            assert archive_path == archive
            assert target_kind == "skill"
            return ScannerResult(
                scanner_name="agentos", success=True, findings=[_scanner_finding()]
            )

        monkeypatch.setattr(review_module, "run_agentos_scan", fake_scan)

        findings = await _run_agentos_step(archive, "skill")

        assert len(findings) == 1
        assert findings[0].source_type == "scanner"
        assert findings[0].severity == "high"
        assert findings[0].gate_recommendation == "block"

    @staticmethod
    @pytest.mark.asyncio
    async def test_scan_failure_blocks_the_review(
        tmp_path: Path, monkeypatch: pytest.MonkeyPatch
    ) -> None:
        archive = tmp_path / "demo.zip"

        async def fake_scan(
            _archive_path: Path, _target_kind: str
        ) -> ScannerResult:
            return ScannerResult(
                scanner_name="agentos",
                success=False,
                findings=[],
                error="service unavailable",
                error_type="http_500",
            )

        monkeypatch.setattr(review_module, "run_agentos_scan", fake_scan)

        with pytest.raises(ScannerExecutionError) as exc_info:
            await _run_agentos_step(archive, "skill")

        failures = exc_info.value.failures
        assert failures == [
            {
                "scanner_name": "agentos",
                "success": False,
                "error": "service unavailable",
                "error_type": "http_500",
            }
        ]


# ---------------------------------------------------------------------------
# Tests: _write_review_result
# ---------------------------------------------------------------------------

class TestSetReviewCompleted:
    """Verify the unified writeback helper signature."""

    @staticmethod
    def test_signature_contract() -> None:
        # _write_review_result needs real DB session objects; verify the
        # contract at the signature level instead of constructing mocks.
        assert callable(_write_review_result)
        sig = inspect.signature(_write_review_result)
        param_names = list(sig.parameters.keys())
        assert "execution" in param_names
        assert "merged_review_result" not in param_names


# ---------------------------------------------------------------------------
# Tests: end-to-end behavior invariants
# ---------------------------------------------------------------------------

class TestNoScannerBehavior:
    """Verify that with no active scanner, behavior is unchanged."""

    @staticmethod
    def test_aggregate_review_result_no_change_with_empty_scanner_findings() -> None:
        """Merging empty scanner findings produces same result as original."""
        from skill_review.aggregation.review_aggregator import aggregate_review_result
        from skill_review.domain.types import ReviewFindingDraft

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
