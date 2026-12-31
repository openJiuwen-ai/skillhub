"""HTTP coverage for the stable download redirect, using SQLite and fake storage."""

from unittest.mock import Mock

import pytest
from fastapi import FastAPI
from fastapi.testclient import TestClient
from sqlalchemy import create_engine
from sqlalchemy.orm import sessionmaker
from sqlalchemy.pool import StaticPool

from plugins_market.clawhub_compat import router as clawhub_router
from plugins_market.core.viewer_context import ANONYMOUS_VIEWER, ViewerContext
from plugins_market.core.http_error_logging import register_exception_handlers
from plugins_market.models.base import Base
from plugins_market.models.market_assets import MarketAssetDB, MarketAssetVersionDB
from plugins_market.repositories import PluginFetchRecordRepository
from plugins_market.routers import plugin
from plugins_market.services import plugin as service


ASSET_ID = "skill-public-then-pending"
DOWNLOAD_PATH = f"/api/v1/plugins/{ASSET_ID}/download"


def _skill_with_pending_new_version(asset_id=ASSET_ID, publisher="owner"):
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
def endpoint(monkeypatch):
    engine = create_engine("sqlite://", connect_args={"check_same_thread": False}, poolclass=StaticPool)
    Base.metadata.create_all(engine)
    db = sessionmaker(bind=engine, autoflush=False)()
    db.add_all(_skill_with_pending_new_version())
    db.commit()
    storage = Mock()
    storage.head_object.return_value = {"success": True, "size": 4, "metadata": {"sha256": "abcd", "size": "4"}}
    storage.presigned_get_url.return_value = "https://storage.example/package.zip?X-Amz-Expires=1800&signature=test"
    gate = Mock(return_value=True)
    release = Mock()
    audit = Mock()
    monkeypatch.setattr(plugin, "cache_set_nx", gate)
    monkeypatch.setattr(plugin, "cache_delete", release)
    monkeypatch.setattr(plugin, "audit_log", audit)
    monkeypatch.setattr(plugin, "get_user_id_from_context", lambda: None)
    monkeypatch.setattr(plugin, "get_user_id_or_none", lambda: None)
    monkeypatch.setattr(PluginFetchRecordRepository, "create_fetch_record", Mock())
    monkeypatch.setattr(service, "_ensure_non_cli_raw_artifact", Mock(return_value=("raw.zip", 4, "abcd")))
    app = FastAPI()
    register_exception_handlers(app, logger=plugin.logger)
    app.include_router(plugin.router, prefix="/api/v1")
    app.include_router(clawhub_router, prefix="/api/v1")

    def override_db():
        return db

    def override_storage():
        return storage

    def override_viewer():
        return ANONYMOUS_VIEWER

    app.dependency_overrides[plugin.get_db] = override_db
    app.dependency_overrides[plugin.get_storage_client] = override_storage
    app.dependency_overrides[plugin.resolve_viewer_context] = override_viewer
    with TestClient(app, follow_redirects=False) as client:
        yield client, storage, gate, release, audit
    db.close()
    engine.dispose()


@pytest.mark.parametrize("cli", [True, False])
def test_redirect_uses_existing_signed_url(endpoint, cli):
    client, storage, gate, release, audit = endpoint
    response = client.get(DOWNLOAD_PATH, params={"is_cli_download": str(cli).lower()})
    assert response.status_code == 302, response.text
    assert response.headers["location"] == storage.presigned_get_url.return_value
    assert "cache-control" not in response.headers
    assert response.headers["x-skill-version"] == "1.0.0"
    assert response.headers["x-skill-name"] == "demo-skill"
    assert response.headers["x-checksum-sha256"] == "abcd"
    assert response.headers["content-disposition"] == 'attachment; filename="demo-skill_1.0.0.zip"'
    storage.presigned_get_url.assert_called_once()
    assert "expires_in" not in storage.presigned_get_url.call_args.kwargs
    assert gate.call_args.args[0].startswith(f"dlcnt:{ASSET_ID}:")
    release.assert_not_called()
    audit.assert_called_once()
    assert audit.call_args.kwargs["resource_id"] == ASSET_ID


@pytest.mark.parametrize("prefix", ["skills", "artifacts"])
@pytest.mark.parametrize("path,cli", [
    (f"{ASSET_ID}/download", False),
    ("demo-skill/1.0.0/download", True),
    ("demo-skill/versions/1.0.0/download", False),
])
def test_direct_download_redirect(endpoint, prefix, path, cli):
    client, storage, gate, release, audit = endpoint
    storage.resolve_object_key.return_value = "package.zip"

    response = client.get(f"/api/v1/{prefix}/{path}", params={"is_cli_download": cli})
    assert response.status_code == 302, response.text
    assert response.headers["location"] == storage.presigned_get_url.return_value
    assert response.headers["cache-control"] == "no-store"
    assert response.headers["x-skill-version"] == "1.0.0"
    key = storage.head_object.call_args.args[0]
    assert key.endswith("demo-skill_1.0.0.zip" if cli else "raw.zip")
    storage.presigned_get_url.assert_called_once_with(key, download_filename="demo-skill_1.0.0.zip")
    storage.resolve_object_key.assert_not_called()
    assert gate.call_args.args[0].startswith(f"dlcnt:{ASSET_ID}:")
    release.assert_not_called()
    assert audit.call_args.kwargs["extra"]["download_mode"] == "302_redirect"


@pytest.mark.parametrize("attributes,expected_id", [
    ({"name": ASSET_ID}, ASSET_ID),
    ({"visibility": "private"}, ASSET_ID),
    ({"public_latest_version": None, "moderation_status": "PENDING"}, ASSET_ID),
    ({"status": "OFFLINE"}, ASSET_ID),
    ({"create_time": 0}, "other-skill"),
    ({"install_count": 0, "create_time": 2}, "other-skill"),
], ids=["id-first", "private", "pending", "offline", "more-installs", "newer"])
def test_direct_download_asset_selection(endpoint, attributes, expected_id):
    client, storage, gate, release, audit = endpoint
    db = client.app.dependency_overrides[plugin.get_db]()
    other, *versions = _skill_with_pending_new_version("other-skill", "other-owner")
    other.install_count = 100
    for field, value in attributes.items():
        setattr(other, field, value)
    db.add_all([other, *versions])
    db.commit()

    response = client.get(f"/api/v1/skills/{other.name}/download")
    assert response.status_code == 302, response.text
    assert audit.call_args.kwargs["resource_id"] == expected_id
    assert gate.call_args.args[0].startswith(f"dlcnt:{expected_id}:")


@pytest.mark.parametrize("path,expected", [
    ("plugins/missing/download", 404),
    ("plugins/demo-skill/download", 404),
    (f"plugins/{ASSET_ID}/download?version=9.0.0", 404),
    (f"plugins/{ASSET_ID}/download?version=2.0.0", 404),
    (f"plugins/{ASSET_ID}/download?version=invalid", 400),
    ("skills/missing/download", 404),
    ("skills/demo-skill/2.0.0/download", 404),
    ("artifacts/demo-skill/versions/9.0.0/download", 404),
])
def test_failed_download_releases_only_its_gate(endpoint, path, expected):
    client, storage, gate, release, audit = endpoint
    response = client.get(f"/api/v1/{path}")
    assert response.status_code == expected, response.text
    release.assert_called_once_with(gate.call_args.args[0])
    storage.presigned_get_url.assert_not_called()
    audit.assert_not_called()


@pytest.mark.parametrize("path", [DOWNLOAD_PATH, "/api/v1/artifacts/demo-skill/download"])
def test_redirect_and_metadata_share_daily_download_count(endpoint, path):
    client, storage, gate, release, audit = endpoint
    gate.side_effect = [True, False, False]
    params = {"version": "1.0.0"}
    metadata = client.get(f"/api/v1/artifacts/{ASSET_ID}", params=params)
    assert metadata.status_code == 200, metadata.text
    data = metadata.json()["data"]
    assert data["asset_id"] == ASSET_ID
    assert data["version"] == "1.0.0"
    assert data["download_url"] == storage.presigned_get_url.return_value

    response = client.get(path, params=params)
    assert response.status_code == 302, response.text
    assert response.headers["location"] == data["download_url"]
    response = client.get(path, params={"version": "2.0.0"})
    assert response.status_code == 404, response.text
    release.assert_not_called()
    assert gate.call_args_list == [gate.call_args_list[0]] * 3
    assert audit.call_count == 2
    db = client.app.dependency_overrides[plugin.get_db]()
    assert db.get(MarketAssetDB, ASSET_ID).install_count == 1


def test_metadata_counted_mirror_daily_gate(endpoint):
    """metadata 响应透传当日去重闸门结果：首下 counted=True，同日重复下载 counted=False。"""
    client, storage, gate, release, audit = endpoint
    gate.side_effect = [True, False]
    params = {"version": "1.0.0"}
    first = client.get(f"/api/v1/artifacts/{ASSET_ID}", params=params)
    assert first.status_code == 200, first.text
    assert first.json()["data"]["counted"] is True
    assert first.json()["data"]["install_count"] == 1

    second = client.get(f"/api/v1/artifacts/{ASSET_ID}", params=params)
    assert second.status_code == 200, second.text
    assert second.json()["data"]["counted"] is False
    assert second.json()["data"]["install_count"] == 1
    release.assert_not_called()
    db = client.app.dependency_overrides[plugin.get_db]()
    assert db.get(MarketAssetDB, ASSET_ID).install_count == 1


@pytest.mark.parametrize("path", [DOWNLOAD_PATH, "/api/v1/skills/demo-skill/download"])
def test_redirect_respects_private_skill_visibility(endpoint, path):
    client, storage, gate, release, audit = endpoint
    db = client.app.dependency_overrides[plugin.get_db]()
    asset = db.get(MarketAssetDB, ASSET_ID)
    asset.visibility = "private"
    db.commit()
    response = client.get(path)
    assert response.status_code == 404
    storage.presigned_get_url.assert_not_called()

    def owner_viewer():
        return ViewerContext(user_id="owner", user_login="owner", is_system_admin=False)

    client.app.dependency_overrides[plugin.resolve_viewer_context] = owner_viewer
    response = client.get(path, params={"version": "2.0.0"})
    assert response.status_code == 302, response.text
    assert response.headers["x-skill-version"] == "2.0.0"


def _seed_pending_only_asset(db) -> None:
    """Insert a pending-only public skill for SH-08 sync visibility checks."""
    pending_asset = MarketAssetDB(
        asset_id="skill-pending-only",
        asset_type="plugin",
        name="pending-only",
        display_name="pending-only",
        publisher_id="owner",
        publisher_name="owner",
        status="PUBLISHED",
        plugin_type="skill",
        latest_version="1.0.0",
        public_latest_version=None,
        moderation_status="PENDING",
        publish_result="pending_moderation",
        visibility="public",
        install_count=0,
        create_time=1,
        update_time=1,
    )
    pending_ver = MarketAssetVersionDB(
        version_id="skill-pending-only-1.0.0",
        asset_id="skill-pending-only",
        version="1.0.0",
        create_time=1,
        moderation_status="PENDING",
        publish_result="pending_moderation",
        status="ACTIVE",
    )
    db.add_all([pending_asset, pending_ver])
    db.commit()


def _as_system_admin_viewer() -> ViewerContext:
    """Return a system-admin ViewerContext matching X-System-Token."""
    return ViewerContext(user_id="system_admin", user_login="system_admin", is_system_admin=True)


def test_system_token_sync_view_hides_pending_versions(request):
    """SH-08 & H1: X-System-Token without X-Agent-Id serves only approved versions."""
    client = request.getfixturevalue("endpoint")[0]
    _seed_pending_only_asset(client.app.dependency_overrides[plugin.get_db]())
    client.app.dependency_overrides[plugin.resolve_viewer_context] = _as_system_admin_viewer
    sync_headers = {"X-System-Token": "sync-header-fixture"}

    ok_default = client.get(f"/api/v1/artifacts/{ASSET_ID}", headers=sync_headers)
    assert ok_default.status_code == 200, ok_default.text
    assert ok_default.json()["data"]["version"] == "1.0.0"

    ok_v1 = client.get(
        f"/api/v1/artifacts/{ASSET_ID}", params={"version": "1.0.0"}, headers=sync_headers
    )
    assert ok_v1.status_code == 200, ok_v1.text
    assert ok_v1.json()["data"]["version"] == "1.0.0"

    blocked_cases = [
        (f"/api/v1/artifacts/{ASSET_ID}", {"version": "2.0.0"}, sync_headers),
        (DOWNLOAD_PATH, {"version": "2.0.0"}, sync_headers),
        (f"/api/v1/artifacts/{ASSET_ID}/2.0.0/download", None, sync_headers),
        ("/api/v1/artifacts/skill-pending-only", {"version": "1.0.0"}, sync_headers),
        ("/api/v1/artifacts/skill-pending-only", None, sync_headers),
        ("/api/v1/artifacts/pending-only/download", None, sync_headers),
        (
            f"/api/v1/artifacts/{ASSET_ID}",
            {"version": "2.0.0"},
            {"X-System-Token": "sync-header-fixture", "X-Agent-Id": "   "},
        ),
    ]
    for url, params, headers in blocked_cases:
        resp = client.get(url, params=params, headers=headers)
        assert resp.status_code == 404, (url, params, resp.text)
        assert "download_url" not in resp.text
        assert "checksum_sha256" not in resp.text


def test_system_token_with_agent_id_and_owner_keep_pending_access(request):
    """X-Agent-Id requests and publisher owners retain access to pending versions."""
    client = request.getfixturevalue("endpoint")[0]
    client.app.dependency_overrides[plugin.resolve_viewer_context] = _as_system_admin_viewer
    with_agent = client.get(
        f"/api/v1/artifacts/{ASSET_ID}",
        params={"version": "2.0.0"},
        headers={"X-System-Token": "sync-header-fixture", "X-Agent-Id": "agent-001"},
    )
    assert with_agent.status_code == 200, with_agent.text
    assert with_agent.json()["data"]["version"] == "2.0.0"

    def owner_viewer() -> ViewerContext:
        return ViewerContext(user_id="owner", user_login="owner", is_system_admin=False)

    client.app.dependency_overrides[plugin.resolve_viewer_context] = owner_viewer
    owner_resp = client.get(f"/api/v1/artifacts/{ASSET_ID}", params={"version": "2.0.0"})
    assert owner_resp.status_code == 200, owner_resp.text
    assert owner_resp.json()["data"]["version"] == "2.0.0"
