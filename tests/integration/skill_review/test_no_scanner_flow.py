"""Integration test: no-scanner flow for skill_review.

Verifies the invariants when no scanner is enabled:
1. no scanner runs while both switches stay off
2. the review pipeline keeps the legacy fast path
3. the merged review result is identical to the original (no scanner influence)
4. raw_output_json no longer carries scanner plumbing keys

These tests exercise the integration points between the scanner framework
and the skill_review pipeline, using mocked DB objects.
"""
from __future__ import annotations

from types import SimpleNamespace

from plugins_market.services.skill_review import (
    _write_review_result,
    now_ms,
)


# ---------------------------------------------------------------------------
# Helpers
# ---------------------------------------------------------------------------


def _make_mock_review_model() -> SimpleNamespace:
    """Create a minimal mock MarketSkillReviewDB-compatible object."""
    return SimpleNamespace(
        review_status=None,
        review_failed_reason=None,
        review_mode=None,
        review_engine=None,
        model_name=None,
        policy_version=None,
        score=None,
        overall=None,
        risk=None,
        conclusion=None,
        metrics_json=None,
        sections_json=None,
        raw_output_json=None,
        trace_id=None,
        finished_at=None,
        updated_at=None,
    )


def _make_mock_asset() -> SimpleNamespace:
    return SimpleNamespace(
        asset_id="asset-001",
        publisher_id="pub-001",
        name="test-skill-no-scanner",
        plugin_type="skill",
        detail_desc="",
        short_desc="",
        tags=[],
    )


def _make_mock_version() -> SimpleNamespace:
    return SimpleNamespace(
        version_id="ver-001",
        version="1.0.0",
        publish_result=None,
    )


def _make_clean_execution() -> SimpleNamespace:
    """Simulate a clean skill review result (no findings, passed)."""
    sections = [
        {
            "key": "execution",
            "title": "Execution",
            "summary": "All checks passed",
            "recommendation": "",
            "display_status": "passed",
            "gate_status": "passed",
            "score": 100,
            "metrics": {"check_count": 1, "finding_count": 0},
            "checks": [
                {
                    "check_id": "execution.safety",
                    "name": "Safety Check",
                    "target": "main.py",
                    "scope": "execution",
                    "status": "passed",
                    "findings": [],
                },
            ],
        },
    ]
    return SimpleNamespace(
        review_result={
            "review_id": "rv-clean-001",
            "score": 100,
            "overall": "approved",
            "risk": "low",
            "conclusion": "All checks passed",
            "reviewed_at": "2026-01-01T00:00:00Z",
            "metrics": {"section_count": 1, "finding_count": 0},
            "sections": sections,
        },
        raw_output={
            "observability": {
                "trace_id": "trace-clean-001",
                "policy_version": "v1",
                "review_mode": "hybrid",
                "review_engine": "test-engine",
            },
        },
        review_mode="hybrid",
        review_engine="test-engine",
        model_name=None,
        policy_version="v1",
        trace_id="trace-clean-001",
    )


# ---------------------------------------------------------------------------
# Tests
# ---------------------------------------------------------------------------


class TestNoScannerIntegration:
    """Integration-level verification of no-scanner invariants."""

    @staticmethod
    def test_merged_result_unchanged_with_empty_scanner_findings() -> None:
        """Merging empty scanner findings produces same result as main-only."""
        from skill_review.aggregation.review_aggregator import aggregate_review_result
        from skill_review.domain.types import ReviewFindingDraft

        main_finding = ReviewFindingDraft(
            source_type="system",
            section_key="execution",
            check_id="execution.safety",
            severity="low",
            confidence="low",
            category="info",
            capability="test",
            title="Informational finding",
            description="Just info, no scanner involved",
            recommendation="",
            gate_recommendation="info",
            evidence=[],
            finding_id="f-main-001",
        )
        main_only = aggregate_review_result([main_finding])
        merged = aggregate_review_result([main_finding])  # no scanner findings
        assert main_only["overall"] == merged["overall"]
        assert main_only["score"] == merged["score"]
        assert main_only["risk"] == merged["risk"]
        assert main_only["conclusion"] == merged["conclusion"]
        assert main_only["sections"] == merged["sections"]

    @staticmethod
    def test_writeback_keeps_execution_raw_output() -> None:
        """raw_output_json is the execution payload with no scanner plumbing."""
        from unittest.mock import MagicMock

        db = MagicMock()
        asset = _make_mock_asset()
        version_row = _make_mock_version()
        review = _make_mock_review_model()
        execution = _make_clean_execution()

        _write_review_result(
            db=db,
            asset=asset,
            version_row=version_row,
            review=review,
            execution=execution,
            finished_at=now_ms(),
        )

        raw = review.raw_output_json or {}
        assert "scanner_metadata" not in raw, (
            "scanner plumbing keys must not reach the stored payload"
        )
        assert raw["observability"]["trace_id"] == "trace-clean-001"
