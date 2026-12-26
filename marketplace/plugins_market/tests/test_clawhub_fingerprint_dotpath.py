# Copyright (c) Huawei Technologies Co., Ltd. 2026. All rights reserved.

"""ClawHub zip fingerprints must keep dotfiles and names that merely contain '..'."""

from __future__ import annotations

import hashlib
import importlib
import io
from unittest.mock import Mock
import zipfile

from fastapi import FastAPI
from fastapi.testclient import TestClient
import pytest
from sqlalchemy import create_engine
from sqlalchemy.orm import sessionmaker
from sqlalchemy.pool import StaticPool

from plugins_market.clawhub_compat.fingerprint import hash_skill_zip, sanitize_zip_path
from plugins_market.core.database import get_db
from plugins_market.core.http_error_logging import register_exception_handlers
from plugins_market.core.s3_storage_client import get_storage_client
from plugins_market.core.viewer_context import ANONYMOUS_VIEWER
from plugins_market.models.base import Base
from plugins_market.models.market_assets import MarketAssetDB, MarketAssetVersionDB
from plugins_market.repositories import PluginFetchRecordRepository
from plugins_market.routers import plugin
from plugins_market.services import plugin as service

clawhub_router = importlib.import_module("plugins_market.clawhub_compat.router")

ASSET_ID = "skill-public-then-pending"

# Fixed members for the JS/Python golden fingerprint. Node (UTF-16 code-unit
# sort, SHA-256 of ``path:sha256`` lines joined by ``\\n``) and
# ``hash_skill_zip`` both yield ``_GOLDEN_FINGERPRINT``.
_GOLDEN_ZIP_MEMBERS: tuple[tuple[str, bytes], ...] = (
    ("SKILL.md", b"hello\n"),
    (".env", b"TOKEN=a\n"),
    (".github/workflows/ci.yml", b"name: ci\n"),
    ("notes/v1..2.md", b"notes\n"),
    ("😀.md", b"grin\n"),
    (".md", b"logo\n"),
)
_GOLDEN_FINGERPRINT = "3080da436524e1c165d8d4c27d28b5bbe2993d2e180703fdcdd6d24516079186"


def _zip_bytes(members: dict[str, bytes] | list[tuple[str, bytes]]) -> bytes:
    items = members.items() if isinstance(members, dict) else members
    buffer = io.BytesIO()
    with zipfile.ZipFile(buffer, "w", compression=zipfile.ZIP_STORED) as archive:
        for name, payload in items:
            archive.writestr(name, payload)
    return buffer.getvalue()


def _skill_with_pending_new_version(asset_id=ASSET_ID, publisher="owner"):
    # Same rows as test_skill_download_redirect so /file can reuse that SQLite harness.
    asset = MarketAssetDB(
        asset_id=asset_id, asset_type="plugin", name="demo-skill", display_name="demo-skill",
        publisher_id=publisher, publisher_name=publisher, status="PUBLISHED", plugin_type="skill",
        latest_version="2.0.0", public_latest_version="1.0.0", moderation_status="APPROVED",
        publish_result="pending_moderation", visibility="public", install_count=0, create_time=1, update_time=2,
    )
    versions = []
    for version, moderation, result in (
        ("1.0.0", "APPROVED", "publish_success"),
        ("2.0.0", "PENDING", "pending_moderation"),
    ):
        version_row = MarketAssetVersionDB(
            version_id=f"{asset_id}-{version}", asset_id=asset_id, version=version,
            create_time=1, moderation_status=moderation, publish_result=result, status="ACTIVE",
        )
        versions.append(version_row)
    return asset, *versions


@pytest.fixture
def file_endpoint(monkeypatch):
    """HTTP harness copied from test_skill_download_redirect, plus a zip fetch stub."""
    engine = create_engine("sqlite://", connect_args={"check_same_thread": False}, poolclass=StaticPool)
    Base.metadata.create_all(engine)
    db = sessionmaker(bind=engine, autoflush=False)()
    db.add_all(_skill_with_pending_new_version())
    db.commit()
    storage = Mock()
    storage.head_object.return_value = {"success": True, "size": 4, "metadata": {"sha256": "abcd", "size": "4"}}
    storage.presigned_get_url.return_value = "https://storage.example/package.zip?X-Amz-Expires=1800&signature=test"
    monkeypatch.setattr(plugin, "cache_set_nx", Mock(return_value=True))
    monkeypatch.setattr(plugin, "cache_delete", Mock())
    monkeypatch.setattr(plugin, "audit_log", Mock())
    monkeypatch.setattr(plugin, "get_user_id_from_context", lambda: None)
    monkeypatch.setattr(plugin, "get_user_id_or_none", lambda: None)
    monkeypatch.setattr(PluginFetchRecordRepository, "create_fetch_record", Mock())
    monkeypatch.setattr(service, "_ensure_non_cli_raw_artifact", Mock(return_value=("raw.zip", 4, "abcd")))
    bundle = _zip_bytes(
        {
            "SKILL.md": b"hello",
            ".github/workflows/ci.yml": b"name: ci\n",
            "notes/v1..2.md": b"notes",
        }
    )
    monkeypatch.setattr(clawhub_router, "_sync_fetch_bytes", lambda url: bundle)
    monkeypatch.setattr(clawhub_router, "_enforce_clawhub_rate_limit", lambda request: None)

    app = FastAPI()
    register_exception_handlers(app, logger=plugin.logger)
    app.include_router(plugin.router, prefix="/api/v1")
    app.include_router(clawhub_router.router, prefix="/api/v1")

    def override_db():
        return db

    def override_storage():
        return storage

    def override_viewer():
        return ANONYMOUS_VIEWER

    app.dependency_overrides[plugin.get_db] = override_db
    app.dependency_overrides[plugin.get_storage_client] = override_storage
    app.dependency_overrides[plugin.resolve_viewer_context] = override_viewer
    app.dependency_overrides[get_db] = override_db
    app.dependency_overrides[get_storage_client] = override_storage
    with TestClient(app, follow_redirects=False) as client:
        yield client
    db.close()
    engine.dispose()


def test_fingerprint_keeps_dotfiles_and_embedded_double_dots() -> None:
    """Dotfiles and names like v1..2.md stay in the fingerprint under their real paths."""
    payload = _zip_bytes(
        {
            "SKILL.md": b"hello",
            ".env": b"TOKEN=a",
            ".github/workflows/ci.yml": b"name: ci\n",
            "notes/v1..2.md": b"notes",
            "..hidden.md": b"hidden",
        }
    )

    rows, _fingerprint = hash_skill_zip(payload)

    assert [row["path"] for row in rows] == [
        "..hidden.md",
        ".env",
        ".github/workflows/ci.yml",
        "SKILL.md",
        "notes/v1..2.md",
    ]


def test_dotfile_bytes_change_the_fingerprint() -> None:
    """Two bundles that differ only in .env must not share a fingerprint."""
    shared = {"SKILL.md": b"---\nname: demo\n---\n"}
    _, fingerprint_a = hash_skill_zip(_zip_bytes({**shared, ".env": b"TOKEN=a"}))
    _, fingerprint_b = hash_skill_zip(_zip_bytes({**shared, ".env": b"TOKEN=b"}))

    assert fingerprint_a != fingerprint_b


def test_duplicate_sanitized_paths_last_member_wins() -> None:
    """SKILL.md and ./SKILL.md collapse to one row; the later zip member wins."""
    first_then_alias = _zip_bytes([("SKILL.md", b"first"), ("./SKILL.md", b"second")])
    alias_then_first = _zip_bytes([("./SKILL.md", b"second"), ("SKILL.md", b"first")])

    rows_a, _fp_a = hash_skill_zip(first_then_alias)
    rows_b, _fp_b = hash_skill_zip(alias_then_first)

    assert [row["path"] for row in rows_a] == ["SKILL.md"]
    assert rows_a[0]["sha256"] == hashlib.sha256(b"second").hexdigest()
    assert [row["path"] for row in rows_b] == ["SKILL.md"]
    assert rows_b[0]["sha256"] == hashlib.sha256(b"first").hexdigest()


def test_same_bytes_duplicate_paths_fingerprint_ignores_zip_order() -> None:
    """Equal content under SKILL.md and ./SKILL.md must not depend on zip order."""
    a = _zip_bytes([("SKILL.md", b"same"), ("./SKILL.md", b"same")])
    b = _zip_bytes([("./SKILL.md", b"same"), ("SKILL.md", b"same")])
    assert hash_skill_zip(a)[1] == hash_skill_zip(b)[1]


def test_fingerprint_sorts_paths_as_utf16_code_units() -> None:
    """😀.md (U+1F600) sorts before .md (U+F8FF), matching JS string comparison."""
    rows, _fingerprint = hash_skill_zip(_zip_bytes({".md": b"logo", "😀.md": b"grin"}))
    assert [row["path"] for row in rows] == ["😀.md", ".md"]


def test_golden_fingerprint_matches_js_utf16_payload() -> None:
    """Frozen digest from Node UTF-16 sort of path:sha256 lines; drift vs clawhub shows here."""
    _rows, fingerprint = hash_skill_zip(_zip_bytes(list(_GOLDEN_ZIP_MEMBERS)))
    assert fingerprint == _GOLDEN_FINGERPRINT


@pytest.mark.parametrize(
    ("raw", "expected"),
    [
        ("./SKILL.md", "SKILL.md"),
        ("/SKILL.md", "SKILL.md"),
        ("//SKILL.md", "SKILL.md"),
        (".env", ".env"),
        (".github/workflows/ci.yml", ".github/workflows/ci.yml"),
        ("notes/v1..2.md", "notes/v1..2.md"),
        ("..hidden.md", "..hidden.md"),
        ("dir\\file.md", "dir/file.md"),
    ],
)
def test_sanitize_zip_path_preserves_filename_dots(raw: str, expected: str) -> None:
    """A leading ./ or every leading slash is removed without eating filename dots."""
    assert sanitize_zip_path(raw) == expected


@pytest.mark.parametrize(
    "raw",
    [
        "",
        "/",
        "../secret.md",
        "/../secret.md",
        "foo/../../secret.md",
        "foo/./bar.md",
        "foo//bar.md",
        "././SKILL.md",
        "dir/",
    ],
)
def test_sanitize_zip_path_rejects_traversal_and_ambiguous_segments(raw: str) -> None:
    """Traversal, empty segments, and a leftover dot segment are left out of the fingerprint."""
    assert sanitize_zip_path(raw) is None


def test_file_endpoint_reads_dotfile_by_real_path(file_endpoint) -> None:
    response = file_endpoint.get(
        f"/api/v1/skills/{ASSET_ID}/file",
        params={"path": ".github/workflows/ci.yml", "version": "1.0.0"},
    )
    assert response.status_code == 200, response.text
    assert response.text == "name: ci\n"


def test_file_endpoint_reads_embedded_double_dot_name(file_endpoint) -> None:
    response = file_endpoint.get(
        f"/api/v1/skills/{ASSET_ID}/file",
        params={"path": "notes/v1..2.md", "version": "1.0.0"},
    )
    assert response.status_code == 200, response.text
    assert response.text == "notes"


def test_file_endpoint_rejects_traversal_path(file_endpoint) -> None:
    response = file_endpoint.get(
        f"/api/v1/skills/{ASSET_ID}/file",
        params={"path": "../secret.md", "version": "1.0.0"},
    )
    assert response.status_code == 400, response.text
    detail = response.json()["detail"]
    assert detail["error"] == "invalid_path"
