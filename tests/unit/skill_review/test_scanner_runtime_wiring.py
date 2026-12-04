"""Wiring tests for passing the published archive to the scanner."""

from __future__ import annotations

import io
import zipfile
from pathlib import Path
from types import SimpleNamespace

import pytest

import plugins_market.services.skill_review as review_module
from plugins_market.services.skill_review import _execute_review_with_scanners
from plugins_market.services.skill_review_scanners import ScannerContext, ScannerResult
from plugins_market.services.skill_review_scanners.registry import ScannerRegistry
from plugins_market.services.skill_review_runtime import build_package_name, run_skill_review


def _zip_bytes(entries: dict[str, str]) -> bytes:
    buffer = io.BytesIO()
    with zipfile.ZipFile(buffer, "w", zipfile.ZIP_DEFLATED) as archive:
        for name, content in entries.items():
            archive.writestr(name, content)
    return buffer.getvalue()


def test_build_package_name_cannot_escape_the_scan_directory() -> None:
    asset = SimpleNamespace(name="../../etc/passwd")
    version_row = SimpleNamespace(version="../../1.0.0")

    name = build_package_name(asset, version_row)

    assert name == "etc-passwd_1.0.0.zip"
    assert "/" not in name
    assert "\\" not in name


def test_runtime_writes_archive_to_requested_path(
    tmp_path: Path, monkeypatch: pytest.MonkeyPatch
) -> None:
    payload = _zip_bytes({"demo-skill/SKILL.md": "# demo"})
    expected_execution = object()

    monkeypatch.setattr(
        "plugins_market.services.skill_review_runtime.create_skill_review_semantic_client",
        lambda: object(),
    )
    monkeypatch.setattr(
        "plugins_market.services.skill_review_runtime.run_core_skill_review",
        lambda **_kwargs: expected_execution,
    )

    asset = SimpleNamespace(
        asset_id="asset-1",
        name="demo",
        plugin_type="skill",
        detail_desc="demo",
        tags=[],
    )
    version_row = SimpleNamespace(version="1.0.0", file_path="skills/demo_1.0.0.zip")
    storage = SimpleNamespace(
        config=SimpleNamespace(bucket_name="bucket"),
        s3_client=SimpleNamespace(
            get_object=lambda **_kwargs: {"Body": io.BytesIO(payload)}
        ),
    )

    archive_path = tmp_path / "demo_1.0.0.zip"
    execution = run_skill_review(
        asset=asset,
        version_row=version_row,
        storage=storage,
        archive_path=archive_path,
    )

    assert execution is expected_execution
    assert archive_path.read_bytes() == payload


@pytest.mark.asyncio
async def test_execute_review_with_scanners_passes_the_archive_path(
    monkeypatch: pytest.MonkeyPatch,
) -> None:
    captured: dict[str, object] = {}

    class RecordingScanner:
        name = "recording"
        display_name = "Recording"
        source_type = "scanner"

        @staticmethod
        def is_available() -> bool:
            return True

        async def scan(self, context: ScannerContext) -> ScannerResult:
            captured["skill_dir"] = context.skill_dir
            captured["target_kind"] = context.target_kind
            captured["exists_during_scan"] = context.skill_dir.is_dir()
            return ScannerResult(
                scanner_name=self.name,
                success=True,
                findings=[],
                metadata={"scanned": True},
            )

        @staticmethod
        def map_finding_to_review_draft(finding):  # pragma: no cover - no findings
            raise AssertionError("no finding expected")

    def fake_run_skill_review(*, asset, version_row, storage, archive_path):
        del asset, version_row, storage
        assert archive_path is not None
        archive_path.write_bytes(_zip_bytes({"demo-skill/SKILL.md": "# demo"}))
        captured["archive_path"] = archive_path
        return SimpleNamespace(review_result={"sections": []}, raw_output={})

    monkeypatch.setattr(
        review_module,
        "build_default_registry",
        lambda: ScannerRegistry([RecordingScanner()]),
    )
    monkeypatch.setattr(review_module, "run_skill_review", fake_run_skill_review)

    execution, finished_at, findings, metadata = await _execute_review_with_scanners(
        asset=SimpleNamespace(plugin_type="skill", name="demo"),
        version_row=SimpleNamespace(version="1.0.0"),
        storage=object(),
        asset_id="asset-1",
        version="1.0.0",
    )

    assert execution.review_result == {"sections": []}
    assert finished_at > 0
    assert findings == []
    assert metadata["recording"]["success"] is True
    assert captured["skill_dir"] != captured["archive_path"]
    assert captured["exists_during_scan"] is True
    assert captured["target_kind"] == "skill"


@pytest.mark.asyncio
async def test_execute_review_without_enabled_scanner_uses_default_temp_archive(
    monkeypatch: pytest.MonkeyPatch,
) -> None:
    captured: dict[str, object] = {}

    def fake_run_skill_review(*, asset, version_row, storage, archive_path=None):
        del asset, version_row, storage
        captured["archive_path"] = archive_path
        return SimpleNamespace(review_result={"sections": []}, raw_output={})

    monkeypatch.setattr(review_module, "build_default_registry", lambda: ScannerRegistry([]))
    monkeypatch.setattr(review_module, "run_skill_review", fake_run_skill_review)

    await _execute_review_with_scanners(
        asset=SimpleNamespace(plugin_type="skill", name="demo"),
        version_row=SimpleNamespace(version="1.0.0"),
        storage=object(),
        asset_id="asset-1",
        version="1.0.0",
    )

    assert captured["archive_path"] is None
