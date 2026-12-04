"""Tests for scanner-only package review."""

from __future__ import annotations

import io
import zipfile
from types import SimpleNamespace

import pytest

import plugins_market.services.plugin as plugin_module
import plugins_market.services.skill_review as review_module
from plugins_market.core.moderation import is_package_scan_plugin_type
from plugins_market.core.publish_result import PUBLISH_RESULT_SUCCESS
from plugins_market.services.skill_review import (
    _execute_review_with_scanners,
    _set_review_completed_merged,
    now_ms,
)
from plugins_market.services.skill_review_scanners import (
    ScannerContext,
    ScannerExecutionError,
    ScannerResult,
)
from plugins_market.services.skill_review_scanners.agentos.adapter import (
    finding_to_scanner_finding,
)
from plugins_market.services.skill_review_scanners.agentos.mapper import (
    map_finding_to_review_draft,
)
from plugins_market.services.skill_review_scanners.registry import ScannerRegistry
from skill_review.aggregation.review_aggregator import (
    aggregate_review_result,
    merge_scanner_findings,
)
from skill_review.domain.check_catalog import (
    get_package_review_check,
)


def _zip_bytes(entries: dict[str, str]) -> bytes:
    buffer = io.BytesIO()
    with zipfile.ZipFile(buffer, "w", zipfile.ZIP_DEFLATED) as archive:
        for name, content in entries.items():
            archive.writestr(name, content)
    return buffer.getvalue()


class _RecordingScanner:
    name = "recording"
    display_name = "Recording"
    source_type = "scanner"

    def __init__(self, captured: dict[str, object]) -> None:
        self._captured = captured

    @staticmethod
    def is_available() -> bool:
        return True

    async def scan(self, context: ScannerContext) -> ScannerResult:
        self._captured["skill_dir"] = context.skill_dir
        self._captured["archive_path"] = context.archive_path
        self._captured["target_kind"] = context.target_kind
        self._captured["exists_during_scan"] = context.skill_dir.is_dir()
        self._captured["archive_exists_during_scan"] = bool(
            context.archive_path and context.archive_path.is_file()
        )
        return ScannerResult(
            scanner_name=self.name,
            success=True,
            findings=[],
            metadata={"scanned": True},
        )

    @staticmethod
    def map_finding_to_review_draft(finding):  # pragma: no cover - no findings
        raise AssertionError("no finding expected")


def _enable_package_scan(monkeypatch: pytest.MonkeyPatch) -> None:
    monkeypatch.setattr(review_module.settings, "package_review_engine", "agentos")
    monkeypatch.setattr(review_module.settings, "package_scan_enabled", True)
    monkeypatch.setattr(review_module.settings, "skill_review_engine", "legacy")


def test_package_scan_excludes_skill_like_types(monkeypatch: pytest.MonkeyPatch) -> None:
    _enable_package_scan(monkeypatch)
    asset_uses_package_scan = plugin_module.__dict__["_asset_uses_package_scan"]

    assert asset_uses_package_scan("skill") is False
    assert asset_uses_package_scan("swarmskill") is False
    assert asset_uses_package_scan("tools") is True


def test_package_scan_type_matches_configured_types() -> None:
    configured = {"tools", "mcp-stdio"}

    assert is_package_scan_plugin_type("TOOLS", configured) is True
    assert is_package_scan_plugin_type("skill", configured) is False


@pytest.mark.asyncio
async def test_package_review_skips_core_skill_review(
    monkeypatch: pytest.MonkeyPatch,
) -> None:
    _enable_package_scan(monkeypatch)
    captured: dict[str, object] = {}
    scanner = _RecordingScanner(captured)

    def fake_download(*, asset, version_row, storage, archive_path):
        del asset, version_row, storage
        archive_path.write_bytes(_zip_bytes({"demo/README.md": "# demo"}))
        captured["archive_path"] = archive_path
        return archive_path

    def fail_core_review(**kwargs):
        raise AssertionError(f"core review must not run for packages: {kwargs}")

    monkeypatch.setattr(
        review_module,
        "build_default_registry",
        lambda: ScannerRegistry([scanner]),
    )
    monkeypatch.setattr(review_module, "download_skill_archive", fake_download)
    monkeypatch.setattr(review_module, "run_skill_review", fail_core_review)

    execution, finished_at, findings, metadata = await _execute_review_with_scanners(
        asset=SimpleNamespace(plugin_type="tools", name="demo"),
        version_row=SimpleNamespace(version="1.0.0"),
        storage=object(),
        asset_id="asset-1",
        version="1.0.0",
    )

    assert execution.review_mode == "scanner_only"
    assert execution.review_engine == "scanner"
    assert execution.raw_output["target_kind"] == "package"
    assert finished_at > 0
    assert findings == []
    assert metadata["recording"]["success"] is True
    assert captured["skill_dir"] != captured["archive_path"]
    assert captured["target_kind"] == "package"
    assert captured["exists_during_scan"] is True
    assert captured["archive_exists_during_scan"] is True


@pytest.mark.asyncio
async def test_package_type_without_enabled_scan_is_skipped(
    monkeypatch: pytest.MonkeyPatch,
) -> None:
    _enable_package_scan(monkeypatch)
    monkeypatch.setattr(
        review_module,
        "build_default_registry",
        lambda: ScannerRegistry([_RecordingScanner({})]),
    )

    result = await _execute_review_with_scanners(
        asset=SimpleNamespace(plugin_type="agent-mcp", name="demo"),
        version_row=SimpleNamespace(version="1.0.0"),
        storage=object(),
        asset_id="asset-1",
        version="1.0.0",
    )
    assert result is None


def test_review_target_enabled_uses_scan_whitelist(monkeypatch: pytest.MonkeyPatch) -> None:
    _enable_package_scan(monkeypatch)
    is_enabled = review_module.__dict__["_is_review_target_enabled"]
    assert is_enabled("skill") is True
    assert is_enabled("tools") is True
    assert is_enabled("agent-mcp") is False


@pytest.mark.asyncio
async def test_package_review_blocks_without_enabled_scanner(
    monkeypatch: pytest.MonkeyPatch,
) -> None:
    _enable_package_scan(monkeypatch)
    monkeypatch.setattr(review_module, "build_default_registry", lambda: ScannerRegistry([]))

    with pytest.raises(ScannerExecutionError):
        await _execute_review_with_scanners(
            asset=SimpleNamespace(plugin_type="tools", name="demo"),
            version_row=SimpleNamespace(version="1.0.0"),
            storage=object(),
            asset_id="asset-1",
            version="1.0.0",
        )


def test_scanner_only_aggregation_hides_empty_skill_sections() -> None:
    result = aggregate_review_result([], only_sections_with_findings=True)

    assert result["overall"] == "approved"
    assert result["score"] == 100
    assert result["sections"] == []


def test_package_aggregation_uses_the_mcp_catalog() -> None:
    from skill_review.domain.types import ReviewFindingDraft

    finding = ReviewFindingDraft(
        source_type="scanner",
        section_key="mcp_security",
        check_id="mcp_plaintext_credential",
        severity="medium",
        confidence="high",
        category="mcp-plaintext-credential",
        capability="llm-D1",
        title="MCP 明文凭据",
        description="mcp.json 中保存了明文 token",
        recommendation="改用运行时注入",
        gate_recommendation="attention",
        evidence=[],
    )
    result = aggregate_review_result(
        [finding],
        only_sections_with_findings=True,
        catalog="package",
    )

    assert result["overall"] == "approved"
    assert [section["key"] for section in result["sections"]] == ["mcp_security"]
    assert result["sections"][0]["checks"][0]["check_id"] == "mcp_plaintext_credential"


def test_package_review_pass_publishes_non_moderated_asset() -> None:
    from unittest.mock import MagicMock

    review = SimpleNamespace(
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
    asset = SimpleNamespace(
        asset_id="asset-tools",
        publisher_id="pub-001",
        name="demo-tools",
        plugin_type="tools",
        detail_desc="",
        short_desc="",
        tags=[],
    )
    version_row = SimpleNamespace(
        version_id="ver-001",
        version="1.0.0",
        publish_result=None,
    )
    execution = SimpleNamespace(
        review_result={"sections": []},
        raw_output={},
        review_mode="scanner_only",
        review_engine="scanner",
        model_name=None,
        policy_version="scanner-only-v1",
        trace_id="scan-tools-1.0.0",
    )
    merged_result = aggregate_review_result([], only_sections_with_findings=True)

    _set_review_completed_merged(
        db=MagicMock(),
        asset=asset,
        version_row=version_row,
        review=review,
        execution=execution,
        merged_review_result=merged_result,
        scanner_metadata_map={"recording": {"success": True}},
        finished_at=now_ms(),
    )

    assert version_row.publish_result == PUBLISH_RESULT_SUCCESS
    assert review.review_status == "passed"
    assert review.sections_json == []


def test_new_agentos_public_finding_flows_to_mcp_check() -> None:
    """A finding without stage/refers_to/verdict still maps end to end."""
    raw = SimpleNamespace(
        rule_id="llm-D1",
        severity="medium",
        confidence=0.8,
        file_path="mcp.json",
        line_number=3,
        evidence='{"token": "plaintext"}',
        risk_point="MCP 配置中保存了明文 token",
        category="mcp-plaintext-credential",
    )

    scanner_finding = finding_to_scanner_finding(raw)
    scanner_finding.extra["target_kind"] = "package"
    draft = map_finding_to_review_draft(scanner_finding)
    result = aggregate_review_result(
        [draft],
        only_sections_with_findings=True,
        catalog="package",
    )

    check = get_package_review_check("mcp_plaintext_credential")
    assert draft.section_key == "mcp_security"
    assert draft.check_id == "mcp_plaintext_credential"
    assert draft.title == check["name"]
    assert draft.recommendation == check["recommendation"]
    assert scanner_finding.finding_id.startswith("llm-D1:")

    section = result["sections"][0]
    assert section["key"] == "mcp_security"
    finding = section["checks"][0]["findings"][0]
    assert finding["finding_id"] == scanner_finding.finding_id
    assert finding["title"] == check["name"]
    assert finding["recommendation"] == check["recommendation"]


def test_skill_mcp_finding_stays_in_skill_catalog() -> None:
    """Skill reviews must not route MCP findings into the package catalog."""
    raw = SimpleNamespace(
        rule_id="llm-D1",
        severity="high",
        confidence=0.9,
        file_path="mcp.json",
        line_number=3,
        evidence='{"token": "plaintext"}',
        risk_point="MCP 配置中保存了明文 token",
        category="mcp-plaintext-credential",
    )
    scanner_finding = finding_to_scanner_finding(raw)
    scanner_finding.extra["target_kind"] = "skill"
    draft = map_finding_to_review_draft(scanner_finding)
    base = aggregate_review_result([], catalog="skill")

    result = merge_scanner_findings(base, [draft], catalog="skill")

    section = next(section for section in result["sections"] if section["key"] == "execution")
    assert draft.section_key == "execution"
    assert draft.check_id == "dynamic_or_shell_execution"
    assert all(section["key"] != "mcp_security" for section in result["sections"])
    assert section["checks"][0]["findings"][0]["finding_id"] == scanner_finding.finding_id
