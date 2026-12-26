# Copyright (c) Huawei Technologies Co., Ltd. 2026. All rights reserved.

"""Regression tests for platform-injected placeholders in MCP manifests (#329).

Covers the narrowed exemption contract: ``${MCP_PACKAGE_ENTRYPOINT}`` is exempt
from the token-schema coverage check only for stdio-mcp packages whose manifest
declares an existing, safe ``integration.entrypoint`` member, with exactly one
occurrence inside the first stdio server's ``args`` and nowhere else.
"""

from __future__ import annotations

import io
import json
import zipfile

import pytest
import yaml

from plugins_market.core.errors import PublishError
from plugins_market.validation.types.agent_mcp import validate_agent_mcp_layout
from plugins_market.validation.zip_utils import DecompressCounter

_MIN_PNG = (
    b"\x89PNG\r\n\x1a\n\x00\x00\x00\rIHDR\x00\x00\x00\x01\x00\x00\x00\x01"
    b"\x08\x06\x00\x00\x00\x1f\x15\xc4\x89\x00\x00\x00\nIDATx\x9cc\x00\x01"
    b"\x00\x00\x05\x00\x01\r\n-\xb4\x00\x00\x00\x00IEND\xaeB`\x82"
)


def _stdio_manifest(name: str, integration: dict | None = None, **extra: object) -> dict:
    manifest_integration = {"type": "stdio-mcp", "file": "mcp.json"}
    manifest_integration.update(integration or {})
    manifest = {
        "version": "1.0.0",
        "package_type": "mcp",
        "id": name,
        "name": name,
        "description": "Test MCP asset",
        "integration": manifest_integration,
    }
    manifest.update(extra)
    return manifest


def _build_mcp_zip(name: str, mcp_json: dict, **kwargs: object) -> bytes:
    """Build a wrapped agent-mcp ZIP.

    Keyword options:
      - ``extra_files``: dict of inner payload members (e.g. ``{"server.py": "..."}``)
      - ``integration``: overrides merged onto the default stdio-mcp integration
      - ``manifest``: override the whole manifest.json dict
    """
    plugin_yaml = yaml.safe_dump(
        {
            "name": name,
            "version": "1.0.0",
            "display_name": name,
            "description": "Test MCP asset",
            "runtime": {"type": "agent-mcp"},
            "metadata": {"author": "system_admin", "tags": []},
        },
        sort_keys=False,
    )
    manifest = kwargs.get("manifest")
    if manifest is None:
        integration_override = kwargs.get("integration")
        manifest = _stdio_manifest(name, integration=integration_override)
    extra_files = kwargs.get("extra_files") or {}
    buf = io.BytesIO()
    with zipfile.ZipFile(buf, "w") as zf:
        zf.writestr(f"{name}/plugin.yaml", plugin_yaml)
        zf.writestr(f"{name}/icon.png", _MIN_PNG)
        prefix = f"{name}/{name}/"
        zf.writestr(prefix + "manifest.json", json.dumps(manifest))
        zf.writestr(prefix + "mcp.json", json.dumps(mcp_json))
        for relative, content in extra_files.items():
            if isinstance(content, str):
                content = content.encode("utf-8")
            zf.writestr(prefix + relative, content)
    return buf.getvalue()


def _validate(name: str, mcp_json: dict, **kwargs: object) -> dict:
    counter = DecompressCounter()
    with zipfile.ZipFile(io.BytesIO(_build_mcp_zip(name, mcp_json, **kwargs))) as zf:
        return validate_agent_mcp_layout(
            zf, f"{name}/", name, counter, outer_version="1.0.0"
        )


# --- Positive: exemption satisfied ------------------------------------------------


def test_platform_entrypoint_placeholder_exemption_requires_declared_entrypoint() -> None:
    result = _validate(
        "runproof",
        {
            "mcpServers": {
                "runproof": {
                    "command": "python",
                    "args": ["-s", "${MCP_PACKAGE_ENTRYPOINT}", "--example"],
                }
            }
        },
        integration={"type": "stdio-mcp", "file": "mcp.json", "entrypoint": "server.py"},
        extra_files={"server.py": "import sys\nprint(sys.argv)\n"},
    )
    assert result["integration_type"] == "stdio-mcp"
    assert result["credentials_type"] is None


# --- Negative: exemption not granted ---------------------------------------------


def test_missing_entrypoint_declaration_still_requires_token_schema() -> None:
    with pytest.raises(PublishError) as exc_info:
        _validate(
            "runproof",
            {
                "mcpServers": {
                    "runproof": {
                        "command": "python",
                        "args": ["-s", "${MCP_PACKAGE_ENTRYPOINT}", "--example"],
                    }
                }
            },
            integration={"type": "stdio-mcp", "file": "mcp.json"},
            extra_files={"server.py": "import sys\nprint(sys.argv)\n"},
        )
    assert "MCP_PACKAGE_ENTRYPOINT" in exc_info.value.detail["message"]
    assert exc_info.value.detail["error"] == "invalid_agent_mcp"


def test_entrypoint_pointing_to_missing_member_is_rejected() -> None:
    with pytest.raises(PublishError) as exc_info:
        _validate(
            "runproof",
            {
                "mcpServers": {
                    "runproof": {
                        "command": "python",
                        "args": ["-s", "${MCP_PACKAGE_ENTRYPOINT}", "--example"],
                    }
                }
            },
            integration={"type": "stdio-mcp", "file": "mcp.json", "entrypoint": "missing.py"},
        )
    assert "integration.entrypoint" in exc_info.value.detail["message"]
    assert "missing.py" in exc_info.value.detail["message"]


def test_entrypoint_unsafe_relative_path_is_rejected() -> None:
    with pytest.raises(PublishError) as exc_info:
        _validate(
            "runproof",
            {
                "mcpServers": {
                    "runproof": {
                        "command": "python",
                        "args": ["-s", "${MCP_PACKAGE_ENTRYPOINT}", "--example"],
                    }
                }
            },
            integration={"type": "stdio-mcp", "file": "mcp.json", "entrypoint": "../server.py"},
        )
    assert "integration.entrypoint" in exc_info.value.detail["message"]


def test_placeholder_in_env_is_not_exempted() -> None:
    with pytest.raises(PublishError) as exc_info:
        _validate(
            "runproof",
            {
                "mcpServers": {
                    "runproof": {
                        "command": "python",
                        "args": ["-s"],
                        "env": {"ENTRYPOINT": "${MCP_PACKAGE_ENTRYPOINT}"},
                    }
                }
            },
            integration={"type": "stdio-mcp", "file": "mcp.json", "entrypoint": "server.py"},
            extra_files={"server.py": "import sys\nprint(sys.argv)\n"},
        )
    assert "MCP_PACKAGE_ENTRYPOINT" in exc_info.value.detail["message"]


def test_placeholder_twice_in_args_is_not_exempted() -> None:
    with pytest.raises(PublishError) as exc_info:
        _validate(
            "runproof",
            {
                "mcpServers": {
                    "runproof": {
                        "command": "python",
                        "args": ["-s", "${MCP_PACKAGE_ENTRYPOINT}", "${MCP_PACKAGE_ENTRYPOINT}"],
                    }
                }
            },
            integration={"type": "stdio-mcp", "file": "mcp.json", "entrypoint": "server.py"},
            extra_files={"server.py": "import sys\nprint(sys.argv)\n"},
        )
    assert "MCP_PACKAGE_ENTRYPOINT" in exc_info.value.detail["message"]


def test_placeholder_in_command_is_not_exempted() -> None:
    with pytest.raises(PublishError) as exc_info:
        _validate(
            "runproof",
            {
                "mcpServers": {
                    "runproof": {
                        "command": "${MCP_PACKAGE_ENTRYPOINT}",
                        "args": ["-s"],
                    }
                }
            },
            integration={"type": "stdio-mcp", "file": "mcp.json", "entrypoint": "server.py"},
            extra_files={"server.py": "import sys\nprint(sys.argv)\n"},
        )
    assert "MCP_PACKAGE_ENTRYPOINT" in exc_info.value.detail["message"]


def test_placeholder_in_remote_mcp_headers_is_not_exempted() -> None:
    manifest = _stdio_manifest("remote-mcp")
    manifest["integration"] = {"type": "remote-mcp", "file": "mcp.json"}
    with pytest.raises(PublishError) as exc_info:
        _validate(
            "remote-mcp",
            {
                "mcpServers": {
                    "remote": {
                        "url": "https://example.com/mcp",
                        "headers": {"X-ENTRY": "${MCP_PACKAGE_ENTRYPOINT}"},
                    }
                }
            },
            manifest=manifest,
        )
    assert "MCP_PACKAGE_ENTRYPOINT" in exc_info.value.detail["message"]


def test_placeholder_in_url_is_not_exempted() -> None:
    manifest = _stdio_manifest("remote-mcp")
    manifest["integration"] = {"type": "remote-mcp", "file": "mcp.json"}
    with pytest.raises(PublishError) as exc_info:
        _validate(
            "remote-mcp",
            {
                "mcpServers": {
                    "remote": {"url": "https://example.com/${MCP_PACKAGE_ENTRYPOINT}"}
                }
            },
            manifest=manifest,
        )
    assert "MCP_PACKAGE_ENTRYPOINT" in exc_info.value.detail["message"]


def test_cli_type_placeholder_is_never_exempted() -> None:
    manifest = _stdio_manifest("cli-tool")
    manifest["integration"] = {"type": "cli", "file": "cli.json"}
    cli_json = {
        "init": {"darwin": "echo", "linux": "echo", "win32": "echo"},
        "versionCheck": {
            "command": {"darwin": "echo", "linux": "echo", "win32": "echo"},
            "minVersion": "1.0.0",
        },
        "status": {"darwin": "echo", "linux": "echo", "win32": "echo"},
        "statusMatch": "ok",
        "auth": [
            {
                "command": {"darwin": "echo ${MCP_PACKAGE_ENTRYPOINT}", "linux": "echo", "win32": "echo"}
            }
        ],
    }
    with pytest.raises(PublishError) as exc_info:
        _validate("cli-tool", {"mcpServers": {}}, manifest=manifest, extra_files={"cli.json": json.dumps(cli_json)})
    assert "MCP_PACKAGE_ENTRYPOINT" in exc_info.value.detail["message"]


def test_custom_credential_placeholder_still_requires_token_schema() -> None:
    with pytest.raises(PublishError) as exc_info:
        _validate(
            "demo-mcp",
            {
                "mcpServers": {
                    "demo": {
                        "command": "python",
                        "args": ["server.py"],
                        "env": {"DEMO_TOKEN": "${DEMO_TOKEN}"},
                    }
                }
            },
            integration={"type": "stdio-mcp", "file": "mcp.json", "entrypoint": "server.py"},
            extra_files={"server.py": "import sys\nprint(sys.argv)\n"},
        )
    assert "DEMO_TOKEN" in exc_info.value.detail["message"]
    assert "MCP_PACKAGE_ENTRYPOINT" not in exc_info.value.detail["message"]


def test_custom_credential_placeholder_allowed_with_token_schema() -> None:
    manifest = _stdio_manifest(
        "demo-mcp",
        integration={"type": "stdio-mcp", "file": "mcp.json", "entrypoint": "server.py"},
        credentials={"type": "token", "file": "token-schema.json"},
    )
    result = _validate(
        "demo-mcp",
        {
            "mcpServers": {
                "demo": {
                    "command": "python",
                    "args": ["${MCP_PACKAGE_ENTRYPOINT}", "--token=${DEMO_TOKEN}"],
                }
            }
        },
        manifest=manifest,
        extra_files={
            "server.py": "import sys\nprint(sys.argv)\n",
            "token-schema.json": json.dumps({"fields": [{"key": "DEMO_TOKEN"}]}),
        },
    )
    assert result["integration_type"] == "stdio-mcp"
    assert result["credentials_type"] == "token"