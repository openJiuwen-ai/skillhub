# Copyright (c) Huawei Technologies Co., Ltd. 2026. All rights reserved.

"""Regression tests for actionable asset publish validation and locale hints (#375)."""

from __future__ import annotations

import hashlib
import io
import json
from pathlib import Path
import zipfile

import pytest
import yaml

from plugins_market.core.errors import PublishError
from plugins_market.services.plugin import publish
from plugins_market.validation.constants import RUNTIME_AGENT_PLUGIN, RUNTIME_AGENT_TEMPLATE
from plugins_market.validation.types.agent_asset import AgentAssetOuterRef, validate_agent_asset_layout
from plugins_market.validation.types.agent_mcp import validate_agent_mcp_layout
from plugins_market.validation.zip_utils import DecompressCounter

_REPO_ROOT = Path(__file__).resolve().parents[3]


def _build_wrapped_zip(
    name: str,
    runtime_type: str,
    outer_version: str,
    inner_files: dict[str, str],
) -> bytes:
    plugin_yaml = yaml.safe_dump(
        {
            "name": name,
            "version": outer_version,
            "display_name": name,
            "description": "Test asset",
            "runtime": {"type": runtime_type},
            "metadata": {"author": "tester", "tags": []},
        },
        sort_keys=False,
    )
    buffer = io.BytesIO()
    with zipfile.ZipFile(buffer, "w") as zf:
        zf.writestr(f"{name}/plugin.yaml", plugin_yaml)
        for rel, content in inner_files.items():
            zf.writestr(f"{name}/{name}/{rel}", content.encode("utf-8"))
    return buffer.getvalue()


def test_agent_asset_version_mismatch_includes_actionable_hint() -> None:
    manifest = json.dumps(
        {
            "package_type": "agent_template",
            "name": "research-expert",
            "version": "2.0.0",
            "description": "Expert description",
        }
    )
    content = _build_wrapped_zip(
        "research-expert",
        RUNTIME_AGENT_TEMPLATE,
        outer_version="1.0.0",
        inner_files={"manifest.json": manifest},
    )
    with zipfile.ZipFile(io.BytesIO(content)) as zf:
        with pytest.raises(PublishError) as exc_info:
            validate_agent_asset_layout(
                zf,
                AgentAssetOuterRef(
                    prefix="research-expert/",
                    name="research-expert",
                    version="1.0.0",
                    runtime_type=RUNTIME_AGENT_TEMPLATE,
                ),
                DecompressCounter(),
            )
    msg = exc_info.value.detail["message"]
    assert "版本不一致" in msg
    assert "plugin.yaml.version" in msg
    assert "research-expert/manifest.json" in msg
    assert "'1.0.0'" in msg and "'2.0.0'" in msg


def test_agent_mcp_version_mismatch_includes_actionable_hint() -> None:
    manifest = json.dumps(
        {
            "package_type": "mcp",
            "id": "citation-mcp",
            "name": "Citation MCP",
            "version": "2.1.0",
            "description": "Citation connector",
            "integration": {"type": "remote-mcp", "file": "mcp.json"},
        }
    )
    mcp_cfg = json.dumps({"transport": "streamable-http", "url": "https://example.com/mcp"})
    content = _build_wrapped_zip(
        "citation-mcp",
        "agent-mcp",
        outer_version="1.0.0",
        inner_files={"manifest.json": manifest, "mcp.json": mcp_cfg},
    )
    with zipfile.ZipFile(io.BytesIO(content)) as zf:
        with pytest.raises(PublishError) as exc_info:
            validate_agent_mcp_layout(
                zf,
                "citation-mcp/",
                "citation-mcp",
                DecompressCounter(),
                outer_version="1.0.0",
            )
    msg = exc_info.value.detail["message"]
    assert "版本不一致" in msg
    assert "plugin.yaml.version" in msg
    assert "citation-mcp/manifest.json" in msg


def test_publish_wrapped_zip_version_mismatch_surfaces_actionable_hint() -> None:
    manifest = json.dumps(
        {
            "package_type": "plugin",
            "id": "demo-plugin",
            "name": "Demo Plugin",
            "version": "2.0.0",
            "description": "Demo plugin",
            "tools": [{"file": "tools/run.py"}],
        }
    )
    content = _build_wrapped_zip(
        "demo-plugin",
        RUNTIME_AGENT_PLUGIN,
        outer_version="1.0.0",
        inner_files={
            "manifest.json": manifest,
            "README.md": "# Demo",
            "tools/run.py": "def run():\n    return True\n",
        },
    )
    checksum = hashlib.sha256(content).hexdigest()
    with pytest.raises(PublishError) as exc_info:
        publish(
            user_id="tester",
            content=content,
            filename="demo-plugin.zip",
            expected_checksum=checksum,
            plugin_id=None,
            plugin_version=None,
            version_desc=None,
            force=False,
            db=None,
            storage=None,
        )
    assert exc_info.value.detail["error"] == "agent_plugin_version_mismatch"
    msg = exc_info.value.detail["message"]
    assert "版本不一致" in msg
    assert "plugin.yaml.version" in msg
    assert "demo-plugin/manifest.json" in msg


def test_publish_request_version_mismatch_names_both_versions(monkeypatch: pytest.MonkeyPatch) -> None:
    manifest = json.dumps(
        {
            "package_type": "plugin",
            "id": "demo-plugin",
            "name": "Demo Plugin",
            "version": "1.0.0",
            "description": "Demo plugin",
            "tools": [{"file": "tools/run.py"}],
        }
    )
    content = _build_wrapped_zip(
        "demo-plugin",
        RUNTIME_AGENT_PLUGIN,
        outer_version="1.0.0",
        inner_files={
            "manifest.json": manifest,
            "README.md": "# Demo",
            "tools/run.py": "def run():\n    return True\n",
        },
    )
    checksum = hashlib.sha256(content).hexdigest()
    monkeypatch.setattr(
        "plugins_market.imports.publish_wrap.prepare_publish_zip_content",
        lambda raw, **_kwargs: raw,
    )
    with pytest.raises(PublishError) as exc_info:
        publish(
            user_id="tester",
            content=content,
            filename="demo-plugin.zip",
            expected_checksum=checksum,
            plugin_id=None,
            plugin_version="2.0.0",
            version_desc=None,
            force=False,
            db=None,
            storage=None,
        )
    assert exc_info.value.detail["error"] == "invalid_version"
    msg = exc_info.value.detail["message"]
    assert "'2.0.0'" in msg and "'1.0.0'" in msg
    assert "plugin.yaml.version" in msg and "manifest.json.version" in msg


@pytest.mark.parametrize("locale_name", ["zh-CN.json", "en-US.json"])
def test_publish_locale_hints_cover_roles_id_folder_and_version_rules(locale_name: str) -> None:
    locale_path = _REPO_ROOT / "frontend" / "src" / "locales" / locale_name
    data = json.loads(locale_path.read_text(encoding="utf-8"))
    pub = data["publish"]

    assert "roles:" in pub["skillErrorTeamSkillRoleNoId"]
    assert "id:" in pub["skillErrorTeamSkillRoleNoId"]
    assert "SKILL.md" in pub["fieldSkillFolderHelp"]
    assert ".zip" in pub["fieldSkillFolderHelp"]
    assert "id:" in pub["fieldSkillFolderSwarmSkillHelp"]
    assert ".zip" in pub["skillErrorMissingSkillMd"]
    assert "plugin.yaml.version" in pub["fieldVersionAgentHelp"]
    assert "manifest.json.version" in pub["fieldVersionAgentHelp"]
    assert "package_type" in pub["fieldAgentZipHelp"]
