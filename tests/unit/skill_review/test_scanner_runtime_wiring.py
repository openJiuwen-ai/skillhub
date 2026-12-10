"""Wiring tests for passing the published archive to the scanner."""

from __future__ import annotations

import io
import zipfile
from pathlib import Path
from types import SimpleNamespace

import pytest

import plugins_market.services.skill_review as review_module
from plugins_market.services.skill_review import _execute_review_with_scanners
from plugins_market.services.skill_review_scanners.base import ScannerResult
from plugins_market.services.skill_review_runtime import (
    build_package_name,
    run_skill_review,
    safe_package_filename,
)


def _zip_bytes(entries: dict[str, str]) -> bytes:
    buffer = io.BytesIO()
    with zipfile.ZipFile(buffer, "w", zipfile.ZIP_DEFLATED) as archive:
        for name, content in entries.items():
            archive.writestr(name, content)
    return buffer.getvalue()


def test_build_package_name_cannot_escape_the_scan_directory() -> None:
    asset = SimpleNamespace(name="../../etc/passwd")
    version_row = SimpleNamespace(version="../../1.0.0")

    name = safe_package_filename(build_package_name(asset, version_row))

    assert name == "etc-passwd_..-..-1.0.0.zip"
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
async def test_execute_review_agentos_engine_scans_the_archive(
    monkeypatch: pytest.MonkeyPatch,
) -> None:
    captured: dict[str, object] = {}

    def fake_download(*, asset, version_row, storage, archive_path):
        del asset, version_row, storage
        archive_path.write_bytes(_zip_bytes({"demo-skill/SKILL.md": "# demo"}))
        captured["archive_path"] = archive_path

    async def fake_scan(archive_path: Path, target_kind: str):
        captured["scan_archive_path"] = archive_path
        captured["target_kind"] = target_kind
        captured["is_file"] = archive_path.is_file()
        return ScannerResult(scanner_name="agentos", success=True, findings=[])

    monkeypatch.setattr(review_module.settings, "skill_review_enabled", True)
    monkeypatch.setattr(review_module.settings, "skill_review_engine", "agentos")
    monkeypatch.setattr(review_module, "download_skill_archive", fake_download)
    monkeypatch.setattr(review_module, "run_agentos_scan", fake_scan)

    execution, finished_at = await _execute_review_with_scanners(
        asset=SimpleNamespace(plugin_type="skill", name="demo"),
        version_row=SimpleNamespace(version="1.0.0"),
        storage=object(),
        asset_id="asset-1",
        version="1.0.0",
    )

    assert execution.review_mode == "scanner"
    sections = execution.review_result["sections"]
    assert sections
    assert all(
        check["status"] == "passed"
        for section in sections
        for check in section["checks"]
    )
    assert finished_at > 0
    assert captured["scan_archive_path"] == captured["archive_path"]
    assert captured["is_file"] is True
    assert captured["target_kind"] == "skill"


@pytest.mark.asyncio
async def test_execute_review_legacy_without_scanner_uses_default_temp_archive(
    monkeypatch: pytest.MonkeyPatch,
) -> None:
    captured: dict[str, object] = {}

    def fake_run_skill_review(*, asset, version_row, storage, archive_path=None):
        del asset, version_row, storage
        captured["archive_path"] = archive_path
        return SimpleNamespace(review_result={"sections": []}, raw_output={})

    monkeypatch.setattr(review_module.settings, "skill_review_enabled", True)
    monkeypatch.setattr(review_module.settings, "skill_review_engine", "legacy")
    monkeypatch.setattr(review_module.settings, "package_scan_enabled", False)
    monkeypatch.setattr(review_module, "run_skill_review", fake_run_skill_review)

    result = await _execute_review_with_scanners(
        asset=SimpleNamespace(plugin_type="skill", name="demo"),
        version_row=SimpleNamespace(version="1.0.0"),
        storage=object(),
        asset_id="asset-1",
        version="1.0.0",
    )

    assert result is not None
    execution, _finished_at = result
    assert execution.review_result == {"sections": []}
    assert captured["archive_path"] is None
