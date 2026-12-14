# Copyright (c) Huawei Technologies Co., Ltd. 2026. All rights reserved.

"""Git 导入条目符号链接拒绝（CWE-59）回归测试。

copytree/copy2 默认解引用符号链接：条目内指向仓库外的链接（如 leak.txt -> /etc/passwd）
会把宿主文件内容打进发布 ZIP。staging 构建前必须整体拒绝符号链接。
"""

from __future__ import annotations

import tempfile
from pathlib import Path

import pytest

from plugins_market.imports.skill_entries import (
    build_simple_skill_staging,
    entry_to_publish_zip,
)


def _can_create_symlinks() -> bool:
    try:
        with tempfile.TemporaryDirectory() as tmp:
            root = Path(tmp)
            (root / "target.txt").write_text("x", encoding="utf-8")
            (root / "link.txt").symlink_to(root / "target.txt")
            return (root / "link.txt").is_symlink()
    except OSError:
        return False


pytestmark = pytest.mark.skipif(
    not _can_create_symlinks(),
    reason="当前环境无法创建符号链接（Windows 需开发者模式/管理员）",
)


def _simple_entry(root: Path) -> Path:
    entry = root / "entry"
    entry.mkdir()
    (entry / "SKILL.md").write_text(
        "---\nname: demo-skill\ndescription: demo\n---\nbody\n", encoding="utf-8"
    )
    return entry


def test_simple_skill_staging_rejects_file_symlink(tmp_path: Path) -> None:
    """条目内文件符号链接（指向条目外的宿主文件）在拷贝前被拒绝，staging 不落已解引用产物。"""
    secret = tmp_path / "secret.txt"
    secret.write_text("TOP_SECRET", encoding="utf-8")
    entry = _simple_entry(tmp_path)
    (entry / "leak.txt").symlink_to(secret)

    staging = tmp_path / "staging"
    with pytest.raises(ValueError, match="symlink_entry_forbidden"):
        build_simple_skill_staging(
            entry, staging, default_version="0.1.0", default_author="tester", default_tags=[]
        )
    assert not (staging / "demo-skill" / "leak.txt").exists()


def test_simple_skill_staging_rejects_symlinked_skill_md(tmp_path: Path) -> None:
    """SKILL.md 本身为符号链接同样拒绝（读取即解引用目标内容）。"""
    entry = tmp_path / "entry"
    entry.mkdir()
    other = tmp_path / "other.md"
    other.write_text(
        "---\nname: demo-skill\ndescription: demo\n---\nbody\n", encoding="utf-8"
    )
    (entry / "SKILL.md").symlink_to(other)

    with pytest.raises(ValueError, match="symlink_entry_forbidden"):
        build_simple_skill_staging(
            entry,
            tmp_path / "staging",
            default_version="0.1.0",
            default_author="tester",
            default_tags=[],
        )


def test_simple_skill_staging_rejects_symlink_in_subdirectory(tmp_path: Path) -> None:
    """子目录内的符号链接也被整体扫描拒绝（walk 全树）。"""
    entry = _simple_entry(tmp_path)
    sub = entry / "assets"
    sub.mkdir()
    secret = tmp_path / "secret.txt"
    secret.write_text("TOP_SECRET", encoding="utf-8")
    (sub / "leak.txt").symlink_to(secret)

    with pytest.raises(ValueError, match="symlink_entry_forbidden"):
        build_simple_skill_staging(
            entry,
            tmp_path / "staging",
            default_version="0.1.0",
            default_author="tester",
            default_tags=[],
        )


def test_simple_skill_staging_allows_clean_entry(tmp_path: Path) -> None:
    """无符号链接的正常条目构建流程不变（回归保护）。"""
    entry = _simple_entry(tmp_path)
    (entry / "assets").mkdir()
    (entry / "assets" / "a.txt").write_text("ok", encoding="utf-8")

    staging = tmp_path / "staging"
    name, version = build_simple_skill_staging(
        entry, staging, default_version="0.1.0", default_author="tester", default_tags=[]
    )
    assert name == "demo-skill"
    assert version == "0.1.0"
    assert (staging / "demo-skill" / "assets" / "a.txt").read_text(encoding="utf-8") == "ok"


def test_entry_to_publish_zip_rejects_symlinked_member(tmp_path: Path) -> None:
    """Git 导入统一入口 entry_to_publish_zip 对符号链接同样拒绝（含标准包/简单包全部分支）。"""
    secret = tmp_path / "secret.txt"
    secret.write_text("TOP_SECRET", encoding="utf-8")
    entry = _simple_entry(tmp_path)
    (entry / "leak.txt").symlink_to(secret)

    with pytest.raises(ValueError, match="symlink_entry_forbidden"):
        entry_to_publish_zip(
            entry,
            entry_key="demo",
            entry_overrides={},
            version_fallback="0.1.0",
            default_author="tester",
            default_tags=[],
        )
