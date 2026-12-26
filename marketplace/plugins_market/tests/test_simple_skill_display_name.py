# Copyright (c) Huawei Technologies Co., Ltd. 2026. All rights reserved.

from __future__ import annotations

import zipfile
from pathlib import Path

import yaml

from plugins_market.imports.skill_entries import entry_to_publish_zip
from plugins_market.validation import extract_plugin_metadata


def _write_simple_skill(root: Path, *, display_name: str | None = None) -> None:
    root.mkdir(parents=True, exist_ok=True)
    lines = ["---", "name: demo-skill"]
    if display_name is not None:
        lines.append(f"display_name: {display_name}")
    lines.extend(["description: Demo skill", "---", "", "# Demo", ""])
    (root / "SKILL.md").write_text("\n".join(lines), encoding="utf-8")


def _plugin_yaml(package: Path) -> dict:
    with zipfile.ZipFile(package) as zf:
        member = next(name for name in zf.namelist() if name.endswith("/plugin.yaml"))
        return yaml.safe_load(zf.read(member).decode("utf-8"))


def _normalize(entry: Path, **overrides: object) -> Path:
    package, _name, _version = entry_to_publish_zip(
        entry,
        entry_key=entry.name,
        entry_overrides=dict(overrides),
        version_fallback="1.0.0",
        default_author="tester",
        default_tags=[],
        allow_multi_asset=True,
        allow_publish_overrides=True,
    )
    return package


def test_simple_skill_uses_frontmatter_display_name(tmp_path: Path) -> None:
    entry = tmp_path / "demo-skill"
    _write_simple_skill(entry, display_name="演示技能")
    package = _normalize(entry)
    try:
        assert _plugin_yaml(package)["display_name"] == "演示技能"
        assert extract_plugin_metadata(package.read_bytes())["display_name"] == "演示技能"
    finally:
        package.unlink(missing_ok=True)


def test_simple_skill_form_display_name_overrides_frontmatter(tmp_path: Path) -> None:
    entry = tmp_path / "demo-skill"
    _write_simple_skill(entry, display_name="演示技能")
    package = _normalize(entry, display_name="表单覆盖名")
    try:
        assert _plugin_yaml(package)["display_name"] == "表单覆盖名"
        assert extract_plugin_metadata(package.read_bytes())["display_name"] == "表单覆盖名"
    finally:
        package.unlink(missing_ok=True)


def test_simple_skill_without_display_name_falls_back_to_asset_name(tmp_path: Path) -> None:
    entry = tmp_path / "demo-skill"
    _write_simple_skill(entry)
    package = _normalize(entry)
    try:
        assert _plugin_yaml(package)["display_name"] == "demo-skill"
    finally:
        package.unlink(missing_ok=True)


def _write_standard_skill(root: Path) -> None:
    root.mkdir(parents=True, exist_ok=True)
    (root / "plugin.yaml").write_text(
        "name: demo-skill" + chr(10)
        + 'version: "1.0.0"' + chr(10)
        + "display_name: 标准技能" + chr(10)
        + "description: Demo skill" + chr(10)
        + "runtime:" + chr(10)
        + "  type: skill" + chr(10)
        + "metadata:" + chr(10)
        + "  author: tester" + chr(10)
        + "  tags: [demo]" + chr(10),
        encoding="utf-8",
    )
    skill_dir = root / "demo-skill"
    skill_dir.mkdir()
    (skill_dir / "SKILL.md").write_text(
        "---" + chr(10) + "name: demo-skill" + chr(10) + "description: Demo skill" + chr(10) + "---" + chr(10),
        encoding="utf-8",
    )


def test_standard_skill_form_display_name_override(tmp_path: Path) -> None:
    entry = tmp_path / "wrapped"
    _write_standard_skill(entry)
    package = _normalize(entry, display_name="表单覆盖名")
    try:
        assert _plugin_yaml(package)["display_name"] == "表单覆盖名"
    finally:
        package.unlink(missing_ok=True)


def test_simple_skill_truncates_overlong_display_name(tmp_path: Path) -> None:
    entry = tmp_path / "demo-skill"
    _write_simple_skill(entry, display_name="长" * 200)
    package = _normalize(entry)
    try:
        assert len(_plugin_yaml(package)["display_name"]) == 128
        assert extract_plugin_metadata(package.read_bytes())["display_name"] == "长" * 128
    finally:
        package.unlink(missing_ok=True)
