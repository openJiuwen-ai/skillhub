# Copyright (c) Huawei Technologies Co., Ltd. 2026. All rights reserved.

"""Old-version app detail metadata must survive a later package rename."""

from __future__ import annotations

import os
from types import SimpleNamespace

os.environ.setdefault("STORE_DB_URL", "mysql+pymysql://test:test@127.0.0.1:3306/test")

import pytest

pytest.importorskip("structlog")
pytest.importorskip("boto3")

from plugins_market.services.plugin import (  # noqa: E402
    _build_artifact_key,
    _load_app_package_metadata,
)
from plugins_market.validation.constants import RUNTIME_APP  # noqa: E402


class _HeadStorage:
    """Minimal storage: head_object / list_keys, as used by artifact key resolution."""

    def __init__(self, objects: dict[str, dict]) -> None:
        self.objects = objects
        self.config = SimpleNamespace(bucket_name="test-bucket")

    def head_object(self, key: str) -> dict:
        if key not in self.objects:
            return {"success": False, "not_found": True}
        return {"success": True, "metadata": dict(self.objects[key])}

    def list_keys(self, prefix: str) -> list[str]:
        return [key for key in self.objects if key.startswith(prefix)]


def _head_meta(
    *,
    size: int = 4096,
    source_size: int = 1024,
    sha256: str = "aa" * 32,
    requires_project: bool = True,
    permissions: str = "ai,fs",
    has_server_script: bool = False,
) -> dict[str, str]:
    return {
        "size": str(size),
        "sha256": sha256,
        "app-source-size": str(source_size),
        "app-requires-project": "true" if requires_project else "false",
        "app-permissions": permissions,
        "app-has-server-script": "true" if has_server_script else "false",
    }


def test_old_version_metadata_survives_package_rename() -> None:
    publisher, asset_id, version = "u1", "aid-1", "1.0"
    old_key = _build_artifact_key(publisher, asset_id, version, "gomoku", RUNTIME_APP)
    new_key = _build_artifact_key(publisher, asset_id, version, "gomoku2", RUNTIME_APP)
    assert old_key != new_key

    sha = "ab" * 32
    storage = _HeadStorage({old_key: _head_meta(size=8192, source_size=2048, sha256=sha, permissions="ai")})
    asset = SimpleNamespace(publisher_id=publisher, asset_id=asset_id, name="gomoku2", plugin_type=RUNTIME_APP)
    version_row = SimpleNamespace(
        version=version,
        file_path=f"apps/{publisher}/{asset_id}/{version}/",
        artifact_sha256="",
    )

    meta = _load_app_package_metadata(asset, version_row, storage)
    assert meta is not None
    assert meta["file_size"] == 8192
    assert meta["source_size"] == 2048
    assert meta["checksum_sha256"] == sha
    assert meta["permissions"] == ["ai"]
    assert meta["requires_project"] is True
    assert meta["has_server_script"] is False


def test_metadata_uses_current_name_key_when_object_exists() -> None:
    publisher, asset_id, version = "u1", "aid-1", "2.0"
    key = _build_artifact_key(publisher, asset_id, version, "gomoku2", RUNTIME_APP)
    storage = _HeadStorage({key: _head_meta(size=100, source_size=50, requires_project=False, has_server_script=True)})
    asset = SimpleNamespace(publisher_id=publisher, asset_id=asset_id, name="gomoku2", plugin_type=RUNTIME_APP)
    version_row = SimpleNamespace(
        version=version,
        file_path=f"apps/{publisher}/{asset_id}/{version}/",
        artifact_sha256="",
    )

    meta = _load_app_package_metadata(asset, version_row, storage)
    assert meta is not None
    assert meta["file_size"] == 100
    assert meta["source_size"] == 50
    assert meta["requires_project"] is False
    assert meta["has_server_script"] is True


def test_metadata_is_none_when_no_object_exists() -> None:
    publisher, asset_id, version = "u1", "aid-1", "1.0"
    asset = SimpleNamespace(publisher_id=publisher, asset_id=asset_id, name="gomoku2", plugin_type=RUNTIME_APP)
    version_row = SimpleNamespace(
        version=version,
        file_path=f"apps/{publisher}/{asset_id}/{version}/",
        artifact_sha256="cc" * 32,
    )
    meta = _load_app_package_metadata(asset, version_row, _HeadStorage({}))
    assert meta is None
