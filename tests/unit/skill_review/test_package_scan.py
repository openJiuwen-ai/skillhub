"""Tests for scanner-only package review."""

from __future__ import annotations

import io
import zipfile
from types import SimpleNamespace

import pytest

import plugins_market.services.plugin as plugin_module
import plugins_market.services.skill_review as review_module
from plugins_market.core.moderation import is_package_scan_plugin_type
from plugins_market.core.publish_result import PUBLISH_RESULT_PENDING_MODERATION
from plugins_market.services.skill_review import (
    _execute_review_with_scanners,
    _write_review_result,
    now_ms,
)
from plugins_market.services.skill_review_scanners.base import (
    ScannerExecutionError,
    ScannerResult,
)
from plugins_market.services.skill_review_scanners.agentos import (
    finding_to_scanner_finding,
)
from plugins_market.services.skill_review_scanners.agentos_mapper import (
    map_finding_to_review_draft,
)
from skill_review.aggregation.review_aggregator import aggregate_review_result
from skill_review.domain.check_catalog import get_review_check


def _zip_bytes(entries: dict[str, str]) -> bytes:
    buffer = io.BytesIO()
    with zipfile.ZipFile(buffer, "w", zipfile.ZIP_DEFLATED) as archive:
        for name, content in entries.items():
            archive.writestr(name, content)
    return buffer.getvalue()


def _enable_package_scan(monkeypatch: pytest.MonkeyPatch) -> None:
    monkeypatch.setattr(review_module.settings, "package_scan_enabled", True)
    monkeypatch.setattr(review_module.settings, "skill_review_enabled", False)
    monkeypatch.setattr(review_module.settings, "skill_review_engine", "legacy")


def _recording_scan(captured: dict[str, object]):
    async def fake_scan(archive_path, target_kind: str = "skill") -> ScannerResult:
        captured["scan_path"] = archive_path
        captured["target_kind"] = target_kind
        captured["is_file_during_scan"] = archive_path.is_file()
        return ScannerResult(scanner_name="agentos", success=True, findings=[])

    return fake_scan


def test_package_scan_excludes_skill_like_types(monkeypatch: pytest.MonkeyPatch) -> None:
    _enable_package_scan(monkeypatch)
    asset_uses_package_scan = plugin_module.__dict__["_asset_uses_package_scan"]

    assert asset_uses_package_scan("skill") is False
    assert asset_uses_package_scan("swarmskill") is False
    assert asset_uses_package_scan("tools") is False
    assert asset_uses_package_scan("agent-mcp") is True


def test_package_scan_type_matches_configured_types() -> None:
    configured = {"agent-mcp"}

    assert is_package_scan_plugin_type("AGENT-MCP", configured) is True
    assert is_package_scan_plugin_type("skill", configured) is False


@pytest.mark.asyncio
async def test_package_review_skips_core_skill_review(
    monkeypatch: pytest.MonkeyPatch,
) -> None:
    _enable_package_scan(monkeypatch)
    captured: dict[str, object] = {}

    def fake_download(*, asset, version_row, storage, archive_path):
        del asset, version_row, storage
        archive_path.write_bytes(_zip_bytes({"demo/README.md": "# demo"}))
        captured["archive_path"] = archive_path
        return archive_path

    def fail_core_review(**kwargs):
        raise AssertionError(f"core review must not run for packages: {kwargs}")

    monkeypatch.setattr(review_module, "download_skill_archive", fake_download)
    monkeypatch.setattr(review_module, "run_skill_review", fail_core_review)
    monkeypatch.setattr(review_module, "run_agentos_scan", _recording_scan(captured))

    execution, finished_at = await _execute_review_with_scanners(
        asset=SimpleNamespace(plugin_type="agent-mcp", name="demo"),
        version_row=SimpleNamespace(version="1.0.0"),
        storage=object(),
        asset_id="asset-1",
        version="1.0.0",
    )

    assert execution.review_mode == "scanner"
    assert execution.review_engine == "scanner"
    assert execution.raw_output["target_kind"] == "package"
    assert finished_at > 0
    sections = execution.review_result["sections"]
    assert sections
    assert all(
        check["status"] == "passed"
        for section in sections
        for check in section["checks"]
    )
    assert captured["scan_path"] == captured["archive_path"]
    assert captured["target_kind"] == "package"
    assert captured["is_file_during_scan"] is True


def test_review_target_enabled_uses_scan_whitelist(monkeypatch: pytest.MonkeyPatch) -> None:
    _enable_package_scan(monkeypatch)
    is_enabled = review_module.__dict__["_is_review_target_enabled"]
    assert is_enabled("skill") is False
    monkeypatch.setattr(review_module.settings, "skill_review_enabled", True)
    assert is_enabled("skill") is True
    assert is_enabled("agent-mcp") is True
    assert is_enabled("tools") is False


@pytest.mark.asyncio
async def test_package_review_blocks_when_scan_fails(
    monkeypatch: pytest.MonkeyPatch,
) -> None:
    _enable_package_scan(monkeypatch)

    async def failed_scan(*_args, **_kwargs) -> ScannerResult:
        return ScannerResult(
            scanner_name="agentos",
            success=False,
            findings=[],
            error="SCANNER_AGENTOS_URL is not configured",
            error_type="config_error",
        )

    def fake_download(*, asset, version_row, storage, archive_path):
        del asset, version_row, storage
        archive_path.write_bytes(_zip_bytes({"demo/README.md": "# demo"}))
        return archive_path

    monkeypatch.setattr(review_module, "download_skill_archive", fake_download)
    monkeypatch.setattr(review_module, "run_agentos_scan", failed_scan)

    with pytest.raises(ScannerExecutionError):
        await _execute_review_with_scanners(
            asset=SimpleNamespace(plugin_type="agent-mcp", name="demo"),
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
        target_kind="package",
    )

    assert result["overall"] == "approved"
    assert [section["key"] for section in result["sections"]] == ["mcp_security"]
    assert result["sections"][0]["checks"][0]["check_id"] == "mcp_plaintext_credential"


def test_package_review_pass_publishes_moderated_asset() -> None:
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
        asset_id="asset-agent-mcp",
        publisher_id="pub-001",
        name="demo-agent-mcp",
        plugin_type="agent-mcp",
        detail_desc="",
        short_desc="",
        tags=[],
    )
    version_row = SimpleNamespace(
        version_id="ver-001",
        version="1.0.0",
        publish_result=None,
        moderation_status=None,
        moderation_reject_reason=None,
    )
    execution = SimpleNamespace(
        review_result={"sections": []},
        raw_output={},
        review_mode="scanner",
        review_engine="scanner",
        model_name=None,
        policy_version="scanner-only-v1",
        trace_id="scan-agent-mcp-1.0.0",
    )
    execution.review_result = aggregate_review_result(
        [], only_sections_with_findings=True, target_kind="package"
    )

    monkeypatch = pytest.MonkeyPatch()
    monkeypatch.setattr(review_module, "notify_review_admins_new_skill_submission", lambda _db: None)
    try:
        _write_review_result(
            db=MagicMock(),
            asset=asset,
            version_row=version_row,
            review=review,
            execution=execution,
            finished_at=now_ms(),
        )
    finally:
        monkeypatch.undo()

    assert version_row.publish_result == PUBLISH_RESULT_PENDING_MODERATION
    assert version_row.moderation_status == "PENDING"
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
        target_kind="package",
    )

    check = get_review_check("mcp_plaintext_credential")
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


def test_skill_mcp_finding_maps_to_execution_section() -> None:
    """Skill MCP findings stay in the skill execution section, not MCP checks."""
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
    result = aggregate_review_result([draft])

    section = next(section for section in result["sections"] if section["key"] == "execution")
    assert draft.section_key == "execution"
    assert draft.check_id == "dynamic_or_shell_execution"
    assert all(section["key"] != "mcp_security" for section in result["sections"])
    assert section["checks"][0]["findings"][0]["finding_id"] == scanner_finding.finding_id


def _viewer_for_package_marketplace():
    viewer_cls = plugin_module.ViewerContext
    return viewer_cls(user_id=None, user_login=None, is_system_admin=False)


def test_marketplace_viewer_hides_failed_package_asset() -> None:
    visible = plugin_module.__dict__["_skill_visible_to_marketplace_viewer"]
    viewer = _viewer_for_package_marketplace()
    failed = SimpleNamespace(
        visibility="public",
        plugin_type="tools",
        publish_result="system_failed",
        public_latest_version="",
    )
    scanning = SimpleNamespace(
        visibility="public",
        plugin_type="tools",
        publish_result="reviewing",
        public_latest_version="",
    )
    legacy = SimpleNamespace(
        visibility="public",
        plugin_type="tools",
        publish_result="",
        public_latest_version="",
    )
    published = SimpleNamespace(
        visibility="public",
        plugin_type="tools",
        publish_result="publish_failed",
        public_latest_version="1.0.0",
    )

    assert visible(failed, viewer, None) is False
    assert visible(scanning, viewer, None) is False
    assert visible(legacy, viewer, None) is True
    assert visible(published, viewer, None) is True


def test_package_publish_enters_human_moderation(monkeypatch: pytest.MonkeyPatch) -> None:
    _enable_package_scan(monkeypatch)
    moderation_for_publish = plugin_module.__dict__["_moderation_for_publish"]

    status, reason = moderation_for_publish(user_id="publisher-1", plugin_type="agent-mcp")

    assert status == "PENDING"
    assert reason is None


def test_skill_catalog_excludes_package_only_sections() -> None:
    from skill_review.domain.check_catalog import list_review_sections

    skill_keys = {section["key"] for section in list_review_sections()}
    package_keys = {section["key"] for section in list_review_sections("package")}

    assert "package_integrity" not in skill_keys
    assert "mcp_security" not in skill_keys
    assert {"package_integrity", "mcp_security"} <= package_keys


def test_duplicate_check_id_stays_in_its_own_section() -> None:
    from skill_review.domain.types import ReviewFindingDraft

    finding = ReviewFindingDraft(
        source_type="scanner",
        section_key="auditability",
        check_id="package_structure_integrity",
        severity="medium",
        confidence="high",
        category="package-structure",
        capability="rule-1",
        title="包结构完整性检查",
        description="结构异常",
        recommendation="修正结构",
        gate_recommendation="attention",
        evidence=[],
    )

    result = aggregate_review_result([finding])
    sections_with_findings = [
        section["key"]
        for section in result["sections"]
        if section["metrics"]["finding_count"] > 0
    ]

    assert sections_with_findings == ["auditability"]


def test_owner_cannot_download_rejected_package_version() -> None:
    viewer_cls = plugin_module.ViewerContext
    viewer = viewer_cls(user_id="publisher-1", user_login="publisher-1", is_system_admin=False)
    asset = SimpleNamespace(
        plugin_type="tools",
        visibility="public",
        publisher_id="publisher-1",
        publish_result="publish_failed",
        public_latest_version="",
        moderation_status="REJECTED",
    )
    version = SimpleNamespace(
        version="1.0.0",
        publish_result="publish_failed",
        moderation_status="REJECTED",
    )

    assert viewer.can_download_skill_version_row(asset, version) is False


def test_legacy_non_moderated_asset_without_public_version_stays_visible() -> None:
    visible = plugin_module.__dict__["_skill_visible_to_marketplace_viewer"]
    viewer = _viewer_for_package_marketplace()
    legacy_success = SimpleNamespace(
        visibility="public",
        plugin_type="tools",
        publish_result="publish_success",
        public_latest_version="",
        moderation_status="APPROVED",
    )

    assert visible(legacy_success, viewer, None) is True


def test_mismatched_section_key_falls_back_to_check_owner() -> None:
    from skill_review.domain.types import ReviewFindingDraft

    finding = ReviewFindingDraft(
        source_type="scanner",
        section_key="mcp_security",
        check_id="main_doc_presence",
        severity="high",
        confidence="high",
        category="other",
        capability="rule-1",
        title="主说明文件检查",
        description="缺少主说明",
        recommendation="补充 SKILL.md",
        gate_recommendation="block",
        evidence=[],
    )

    result = aggregate_review_result([finding])
    auditability = next(
        section for section in result["sections"] if section["key"] == "auditability"
    )

    assert auditability["metrics"]["finding_count"] == 1
    assert result["overall"] == "rejected"
