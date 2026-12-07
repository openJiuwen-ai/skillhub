from __future__ import annotations

import io
import json
import zipfile
from pathlib import Path

import pytest
import yaml

from plugins_market.core.errors import PublishError
from plugins_market.imports.publish_wrap import (
    PublishMetadataOverrides,
    _extract_wrapped_native_entry,
    prepare_publish_zip_content,
)
from plugins_market.validation import extract_plugin_metadata


def _write_raw_agent_plugin(entry: Path, *, name: str = "wellness-plugin") -> None:
    (entry / "tools").mkdir(parents=True)
    manifest = {
        "version": "1.2.3",
        "package_type": "plugin",
        "id": name,
        "name": "Wellness fallback",
        "description": "Fallback description",
        "display_name": {"zh": "健康生活插件"},
        "display_description": {"zh": "健康工具集"},
        "tools": [{"file": "tools/wellness.py"}],
    }
    (entry / "manifest.json").write_text(json.dumps(manifest), encoding="utf-8")
    (entry / "README.md").write_text("# Wellness", encoding="utf-8")
    (entry / "tools" / "wellness.py").write_text("def run():\n    return True\n", encoding="utf-8")


def _zip_dir(entry: Path, out: Path) -> None:
    with zipfile.ZipFile(out, "w", zipfile.ZIP_DEFLATED) as zf:
        for path in entry.rglob("*"):
            if path.is_file():
                zf.write(path, path.relative_to(entry.parent).as_posix())


def _zip_text(content: bytes, suffix: str) -> str:
    with zipfile.ZipFile(io.BytesIO(content)) as zf:
        member = next(name for name in zf.namelist() if name.endswith(suffix))
        return zf.read(member).decode("utf-8")


def test_prepare_publish_wraps_bare_agent_plugin_with_form_overrides(tmp_path: Path) -> None:
    entry = tmp_path / "wellness-life-steward"
    _write_raw_agent_plugin(entry, name="wellness-life-steward")
    raw_zip = tmp_path / "raw.zip"
    _zip_dir(entry, raw_zip)
    content = raw_zip.read_bytes()

    wrapped = prepare_publish_zip_content(
        content,
        filename="wellness-life-steward.zip",
        overrides=PublishMetadataOverrides(
            asset_name="renamed-plugin",
            version="2.0.0",
            display_name="重命名插件",
            description="表单描述",
            tags=["健康"],
        ),
        default_author="tester",
    )

    metadata = extract_plugin_metadata(wrapped)
    plugin_yaml = yaml.safe_load(_zip_text(wrapped, "/plugin.yaml"))
    manifest = json.loads(_zip_text(wrapped, "/manifest.json"))

    assert metadata["asset_type"] == "agent-plugin"
    assert plugin_yaml["name"] == "renamed-plugin"
    assert plugin_yaml["version"] == "2.0.0"
    assert plugin_yaml["display_name"] == "重命名插件"
    assert plugin_yaml["description"] == "表单描述"
    assert plugin_yaml["metadata"]["tags"] == ["健康"]
    assert manifest["id"] == "renamed-plugin"
    assert manifest["version"] == "2.0.0"


def test_prepare_publish_wraps_bare_agent_mcp_requires_version(tmp_path: Path) -> None:
    entry = tmp_path / "amap"
    entry.mkdir()
    (entry / "manifest.json").write_text(
        json.dumps(
            {
                "package_type": "mcp",
                "id": "amap",
                "name": "高德地图",
                "description": "地图查询能力",
                "integration": {"type": "remote-mcp", "file": "mcp.json"},
            }
        ),
        encoding="utf-8",
    )
    (entry / "mcp.json").write_text(
        json.dumps({"mcpServers": {"amap-maps": {"url": "https://example.com/mcp"}}}),
        encoding="utf-8",
    )
    raw_zip = tmp_path / "raw.zip"
    _zip_dir(entry, raw_zip)

    with pytest.raises(PublishError, match="version"):
        prepare_publish_zip_content(
            raw_zip.read_bytes(),
            filename="amap.zip",
            overrides=PublishMetadataOverrides(asset_name="amap"),
            default_author="tester",
        )


def test_prepare_publish_wraps_bare_agent_mcp_with_manifest_version(tmp_path: Path) -> None:
    entry = tmp_path / "amap"
    entry.mkdir()
    (entry / "manifest.json").write_text(
        json.dumps(
            {
                "version": "3.1.4",
                "package_type": "mcp",
                "id": "amap",
                "name": "高德地图",
                "description": "地图查询能力",
                "integration": {"type": "remote-mcp", "file": "mcp.json"},
            }
        ),
        encoding="utf-8",
    )
    (entry / "mcp.json").write_text(
        json.dumps({"mcpServers": {"amap-maps": {"url": "https://example.com/mcp"}}}),
        encoding="utf-8",
    )
    raw_zip = tmp_path / "raw.zip"
    _zip_dir(entry, raw_zip)

    wrapped = prepare_publish_zip_content(
        raw_zip.read_bytes(),
        filename="amap.zip",
        overrides=PublishMetadataOverrides(asset_name="amap"),
        default_author="tester",
    )
    plugin_yaml = yaml.safe_load(_zip_text(wrapped, "/plugin.yaml"))
    assert plugin_yaml["version"] == "3.1.4"


def _write_wrapped_skill(entry: Path, *, name: str = "demo-skill") -> None:
    skill_dir = entry / name
    skill_dir.mkdir(parents=True)
    (skill_dir / "SKILL.md").write_text(
        f"---\nname: {name}\ndescription: Demo skill\n---\n# Demo\n",
        encoding="utf-8",
    )
    (entry / "plugin.yaml").write_text(
        yaml.safe_dump(
            {
                "name": name,
                "version": "1.0.0",
                "display_name": "Demo Skill",
                "description": "from package",
                "runtime": {"type": "skill"},
                "metadata": {"author": "tester", "tags": ["demo"]},
            },
            allow_unicode=True,
            sort_keys=False,
        ),
        encoding="utf-8",
    )


def test_prepare_publish_keeps_skill_permissions_on_version_override(tmp_path: Path) -> None:
    entry = tmp_path / "demo-skill-pkg"
    _write_wrapped_skill(entry)
    permissions = {"tools": {"bash": "ask"}, "version": 2}
    (entry / "demo-skill" / "skill_permissions.json").write_text(
        json.dumps(permissions, ensure_ascii=False),
        encoding="utf-8",
    )
    raw_zip = tmp_path / "skill.zip"
    _zip_dir(entry, raw_zip)

    wrapped = prepare_publish_zip_content(
        raw_zip.read_bytes(),
        filename="demo-skill.zip",
        overrides=PublishMetadataOverrides(version="1.0.1"),
        default_author="tester",
    )

    assert json.loads(_zip_text(wrapped, "/skill_permissions.json")) == permissions


def test_prepare_publish_applies_version_override_on_wrapped_skill(tmp_path: Path) -> None:
    entry = tmp_path / "demo-skill-pkg"
    _write_wrapped_skill(entry)
    raw_zip = tmp_path / "skill.zip"
    _zip_dir(entry, raw_zip)

    wrapped = prepare_publish_zip_content(
        raw_zip.read_bytes(),
        filename="demo-skill.zip",
        overrides=PublishMetadataOverrides(version="2.0.0"),
        default_author="tester",
    )

    plugin_yaml = yaml.safe_load(_zip_text(wrapped, "/plugin.yaml"))
    metadata = extract_plugin_metadata(wrapped)

    assert plugin_yaml["version"] == "2.0.0"
    assert metadata["version"] == "2.0.0"
    assert metadata["plugin_type"] == "skill"


def test_prepare_publish_wraps_skill_zip_with_dir_placeholder_file(tmp_path: Path) -> None:
    """Zip directory stored as a file member must not 500 when nested files follow.

    Reproduces: FileExistsError .../entry/scripts during plugin_version re-wrap.
    """
    name = "safe-review"
    buf = io.BytesIO()
    plugin_yaml = yaml.safe_dump(
        {
            "name": name,
            "version": "1.0.0",
            "display_name": "Safe Review",
            "description": "demo",
            "runtime": {"type": "skill"},
            "metadata": {"author": "tester", "tags": ["demo"]},
        },
        allow_unicode=True,
        sort_keys=False,
    )
    skill_md = f"---\nname: {name}\ndescription: Demo skill\n---\n# Demo\n"
    with zipfile.ZipFile(buf, "w", zipfile.ZIP_DEFLATED) as zf:
        zf.writestr(f"{name}-1.0.0/plugin.yaml", plugin_yaml)
        zf.writestr(f"{name}-1.0.0/{name}/SKILL.md", skill_md)
        zf.writestr(f"{name}-1.0.0/{name}/scripts", b"")
        zf.writestr(f"{name}-1.0.0/{name}/scripts/run.sh", "#!/bin/sh\necho ok\n")

    wrapped = prepare_publish_zip_content(
        buf.getvalue(),
        filename="safe-review-skill.zip",
        overrides=PublishMetadataOverrides(version="1.29807120.55"),
        default_author="tester",
    )
    metadata = extract_plugin_metadata(wrapped)
    assert metadata["name"] == name
    assert metadata["version"] == "1.29807120.55"
    assert any(
        member.replace("\\", "/").endswith("/scripts/run.sh")
        for member in zipfile.ZipFile(io.BytesIO(wrapped)).namelist()
    )


def _zip_entry_bytes(path: Path) -> bytes:
    buf = io.BytesIO()
    with zipfile.ZipFile(buf, "w", zipfile.ZIP_DEFLATED) as zf:
        zf.write(path, path.relative_to(path.parent).as_posix())
    return buf.getvalue()


def _wrapped_entry_with_bad_path(entry: Path, payload_path: str) -> bytes:
    buf = io.BytesIO()
    with zipfile.ZipFile(buf, "w", zipfile.ZIP_DEFLATED) as zf:
        for path in entry.rglob("*"):
            if path.is_file():
                zf.write(path, path.relative_to(entry.parent).as_posix())
        zf.writestr(payload_path, "not allowed outside the extraction directory")
    return buf.getvalue()


@pytest.mark.parametrize(
    "bad_path",
    [
        "demo-skill-1.0.0/demo-skill/../../../f001-escaped.txt",
        "demo-skill-1.0.0/demo-skill/..\\..\\f001-backslash.txt",
        "demo-skill-1.0.0/demo-skill/C:/f001-drive.txt",
        "/demo-skill-1.0.0/demo-skill/f001-absolute.txt",
        "demo-skill-1.0.0/../f001-plugin-path.txt",
    ],
)
def test_wrapped_native_rejects_traversal_without_outside_writes(
    tmp_path: Path, bad_path: str,
) -> None:
    entry = tmp_path / "demo-skill-1.0.0"
    _write_wrapped_skill(entry)
    dest = tmp_path / "extract"
    dest.mkdir()

    with pytest.raises(PublishError) as raised:
        _extract_wrapped_native_entry(
            _wrapped_entry_with_bad_path(entry, bad_path), dest,
        )

    assert raised.value.status_code == 400
    assert list(dest.iterdir()) == []
    assert not (tmp_path / "f001-escaped.txt").exists()
    assert not (tmp_path / "f001-backslash.txt").exists()


def test_wrapped_native_rejects_symlink_before_extraction(tmp_path: Path) -> None:
    entry = tmp_path / "demo-skill-1.0.0"
    _write_wrapped_skill(entry)
    buf = io.BytesIO()
    with zipfile.ZipFile(buf, "w") as zf:
        for path in entry.rglob("*"):
            if path.is_file():
                zf.write(path, path.relative_to(entry.parent).as_posix())
        link = zipfile.ZipInfo("demo-skill-1.0.0/demo-skill/link")
        link.create_system = 3
        link.external_attr = 0o120777 << 16
        zf.writestr(link, "../../outside")
    dest = tmp_path / "extract"
    dest.mkdir()

    with pytest.raises(PublishError, match="符号链接"):
        _extract_wrapped_native_entry(buf.getvalue(), dest)
    assert list(dest.iterdir()) == []


def test_wrapped_native_rejects_duplicate_normalized_paths(tmp_path: Path) -> None:
    entry = tmp_path / "demo-skill-1.0.0"
    _write_wrapped_skill(entry)
    buf = io.BytesIO()
    with zipfile.ZipFile(buf, "w") as zf:
        for path in entry.rglob("*"):
            if path.is_file():
                zf.write(path, path.relative_to(entry.parent).as_posix())
        zf.writestr("demo-skill-1.0.0/demo-skill/./SKILL.md", "overwritten")
    dest = tmp_path / "extract"
    dest.mkdir()

    with pytest.raises(PublishError, match="重复文件路径"):
        _extract_wrapped_native_entry(buf.getvalue(), dest)


def test_prepare_publish_leaves_wrapped_package_when_overrides_match(tmp_path: Path) -> None:
    entry = tmp_path / "wellness-life-steward"
    _write_raw_agent_plugin(entry, name="wellness-life-steward")
    from plugins_market.imports.skill_entries import entry_to_publish_zip

    publish_zip, _name, _version = entry_to_publish_zip(
        entry,
        entry_key=entry.name,
        entry_overrides={},
        version_fallback="0.0.1",
        default_author="tester",
        default_tags=[],
        allow_multi_asset=True,
    )
    try:
        original = publish_zip.read_bytes()
        same = prepare_publish_zip_content(
            original,
            filename="wrapped.zip",
            overrides=PublishMetadataOverrides(
                asset_name="wellness-life-steward",
                version="1.2.3",
                display_name="健康生活插件",
                description="健康工具集",
            ),
            default_author="tester",
        )
        assert same == original
    finally:
        publish_zip.unlink(missing_ok=True)


def test_prepare_publish_wraps_bare_system_plugin(tmp_path: Path) -> None:
    entry = tmp_path / "auth_login_demo"
    entry.mkdir()
    (entry / "manifest.json").write_text(
        json.dumps(
            {
                "schemaVersion": 1,
                "package_type": "extension",
                "package": {
                    "id": "webui.login-demo",
                    "version": "1.0.0",
                    "domain": "gateway",
                },
                "display": {
                    "name": {"zh": "认证与登录"},
                    "description": {"zh": "登录页面与鉴权"},
                    "details": {"zh": "## 功能\n登录页面"},
                    "tags": [{"zh": "登录"}],
                    "events": [{"name": "ui.ready", "description": {"zh": "渲染"}}],
                },
                "extensions": [
                    {
                        "id": "login-demo",
                        "runtime": "backend",
                        "module": "auth_login_demo/extensions.py",
                    }
                ],
            },
            ensure_ascii=False,
        ),
        encoding="utf-8",
    )
    (entry / "README.md").write_text("# 登录插件", encoding="utf-8")
    raw_zip = tmp_path / "raw.zip"
    _zip_dir(entry, raw_zip)

    wrapped = prepare_publish_zip_content(
        raw_zip.read_bytes(),
        filename="auth_login_demo.zip",
        overrides=PublishMetadataOverrides(),
        default_author="tester",
    )

    metadata = extract_plugin_metadata(wrapped)
    plugin_yaml = yaml.safe_load(_zip_text(wrapped, "/plugin.yaml"))
    assert metadata["plugin_type"] == "system-plugin"
    assert metadata["display_name"] == "认证与登录"
    assert metadata["detail_desc"] == "# 登录插件"
    assert plugin_yaml["name"] == "webui.login-demo"
    assert plugin_yaml["version"] == "1.0.0"
    assert plugin_yaml["runtime"]["type"] == "system-plugin"
