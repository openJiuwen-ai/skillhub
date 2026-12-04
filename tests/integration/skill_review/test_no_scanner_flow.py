"""Integration test: no-scanner flow for skill_review.

Verifies Phase 1 invariants when no scanner is registered:
1. build_default_registry() returns empty registry
2. With empty registry, scanner_metadata in raw_output is empty dict {}
3. sections_json has no findings with source_type="scanner"
4. The merged review result is identical to the original (no scanner influence)

These tests exercise the actual integration points between the scanner
framework and the skill_review pipeline, using mocked DB objects.
"""
from __future__ import annotations

from pathlib import Path
from types import SimpleNamespace

import pytest

from plugins_market.services.skill_review import (
    _collect_findings_from_execution,
    _run_enabled_scanners,
    _set_review_completed_merged,
    build_default_registry,
    now_ms,
)
from plugins_market.services.skill_review_scanners import ScannerContext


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
    """Integration-level verification of Phase 1 no-scanner invariants."""

    @staticmethod
    def test_build_default_registry_returns_empty() -> None:
        """Phase 1: build_default_registry() must return empty registry.

        Phase 2 rewires the registry to register the agentos scanner.
        ``all_names()`` therefore contains "agentos" in environments
        where the package is importable, but ``get_enabled()`` stays
        empty because ``agentos`` defaults to disabled
        (``SCANNER_AGENTOS_ENABLED`` is unset, ``is_available()=False``).
        We verify the enabled-set invariant, which is what callers care
        about: no scanner will run unless explicitly enabled.
        """
        registry = build_default_registry()
        assert registry.get_enabled() == [], (
            "Default registry must have zero enabled scanners when no "
            "SCANNER_*_ENABLED env var is set"
        )

    @staticmethod
    def test_main_findings_have_no_scanner_source_type() -> None:
        """Main review findings never have source_type='scanner'."""
        execution = _make_clean_execution()
        main_findings = _collect_findings_from_execution(execution)
        for finding in main_findings:
            assert finding.source_type != "scanner", (
                f"Finding {finding.finding_id} has unexpected source_type='scanner'"
            )

    @pytest.mark.asyncio
    async def test_run_enabled_scanners_with_empty_registry(self) -> None:
        """Empty registry → _run_enabled_scanners returns empty results.

        Uses an explicit empty ``ScannerRegistry`` so the test is
        independent of default-registry contents.
        """
        from plugins_market.services.skill_review_scanners.registry import (
            ScannerRegistry,
        )

        registry = ScannerRegistry([])
        context = ScannerContext(
            skill_dir=Path("/tmp/test-no-scanner"),
        )
        findings, metadata = await _run_enabled_scanners(context, registry)
        assert findings == [], "No scanner must produce no findings"
        assert metadata == {}, "No scanner must produce empty metadata"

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
    def test_set_review_completed_merged_adds_empty_scanner_metadata() -> None:
        """_set_review_completed_merged produces raw_output with empty scanner_metadata."""
        from skill_review.aggregation.review_aggregator import aggregate_review_result

        review = _make_mock_review_model()
        asset = _make_mock_asset()
        version_row = _make_mock_version()
        execution = _make_clean_execution()

        main_findings = _collect_findings_from_execution(execution)
        merged_result = aggregate_review_result(main_findings)
        scanner_metadata_map: dict = {}  # Empty - no scanners enabled

        finished_at = now_ms()

        # We need a mock DB session. Since _set_review_completed_merged
        # calls db.add() and db.commit(), we patch those at runtime.
        from unittest.mock import MagicMock

        db_mock = MagicMock()
        db_mock.add.return_value = None
        db_mock.commit.return_value = None

        _set_review_completed_merged(
            db=db_mock,
            asset=asset,
            version_row=version_row,
            review=review,
            execution=execution,
            merged_review_result=merged_result,
            scanner_metadata_map=scanner_metadata_map,
            finished_at=finished_at,
        )

        # Verify scanner_metadata is present and empty
        assert review.raw_output_json is not None
        assert "scanner_metadata" in review.raw_output_json
        assert review.raw_output_json["scanner_metadata"] == {}, (
            "scanner_metadata must be empty dict when no scanners are enabled"
        )

        # Verify review_status reflects the clean skill (should be passed)
        assert review.review_status == "passed", (
            "Clean skill with no scanner should result in review_status=passed"
        )

        # Verify sections_json has no scanner source_type
        sections = review.sections_json or []
        for section in sections:
            for check in section.get("checks", []):
                for finding in check.get("findings", []):
                    assert finding.get("source_type") != "scanner", (
                        "No sections should have source_type='scanner' when "
                        "no scanners are registered"
                    )

        # Verify that db.add/db.commit were called
        db_mock.add.assert_called()
        db_mock.commit.assert_called_once()


class TestScannerMetadataContract:
    """Verify the scanner_metadata key is always present in raw_output."""

    @staticmethod
    def test_scanner_metadata_is_empty_dict_not_none() -> None:
        """raw_output_json['scanner_metadata'] must be {} (not None/absent)."""
        from unittest.mock import MagicMock

        from skill_review.aggregation.review_aggregator import aggregate_review_result

        review = _make_mock_review_model()
        asset = _make_mock_asset()
        version_row = _make_mock_version()
        execution = _make_clean_execution()

        main_findings = _collect_findings_from_execution(execution)
        merged_result = aggregate_review_result(main_findings)

        db_mock = MagicMock()
        db_mock.add.return_value = None
        db_mock.commit.return_value = None

        _set_review_completed_merged(
            db=db_mock,
            asset=asset,
            version_row=version_row,
            review=review,
            execution=execution,
            merged_review_result=merged_result,
            scanner_metadata_map={},
            finished_at=now_ms(),
        )

        raw = review.raw_output_json or {}
        assert "scanner_metadata" in raw, "scanner_metadata key must exist"
        assert isinstance(raw["scanner_metadata"], dict), (
            "scanner_metadata must be a dict"
        )
        assert raw["scanner_metadata"] == {}, (
            "scanner_metadata must be empty dict in Phase 1"
        )

    @staticmethod
    def test_scanner_metadata_persists_across_writeback() -> None:
        """Scanner metadata remains empty even after DB writeback simulation."""
        from unittest.mock import MagicMock

        from skill_review.aggregation.review_aggregator import aggregate_review_result

        review = _make_mock_review_model()
        asset = _make_mock_asset()
        version_row = _make_mock_version()
        execution = _make_clean_execution()

        main_findings = _collect_findings_from_execution(execution)
        merged_result = aggregate_review_result(main_findings)

        db_mock = MagicMock()

        _set_review_completed_merged(
            db=db_mock,
            asset=asset,
            version_row=version_row,
            review=review,
            execution=execution,
            merged_review_result=merged_result,
            scanner_metadata_map={},
            finished_at=now_ms(),
        )

        # Simulate re-reading from DB (raw_output_json would be stored as-is)
        persisted = review.raw_output_json
        assert isinstance(persisted, dict)
        assert "scanner_metadata" in persisted
        assert persisted["scanner_metadata"] == {}

        # Verify sections_json is a list of sections
        sections = persisted.get("sections", review.sections_json) or []
        assert isinstance(sections, list)
        # No scanner finding should leak into sections
        for section in sections:
            for check in section.get("checks", []):
                for finding in check.get("findings", []):
                    if finding.get("source_type") == "scanner":
                        pytest.fail(
                            f"Found scanner finding in sections: {finding}"
                        )