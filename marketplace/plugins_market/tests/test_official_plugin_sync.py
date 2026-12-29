# Copyright (c) Huawei Technologies Co., Ltd. 2026. All rights reserved.

"""Exercise the real importer and market version tables, without a live object store."""
import hashlib
import hmac
import json
import shutil
import subprocess
from pathlib import Path, PurePosixPath
from unittest.mock import Mock

import pytest
from fastapi import FastAPI
from fastapi.testclient import TestClient
from sqlalchemy import create_engine
from sqlalchemy.orm import sessionmaker

from plugins_market.core.auth import AuthContext, require_auth
from plugins_market.core.config import settings
from plugins_market.models.base import Base
from plugins_market.models.market_assets import MarketAssetDB, MarketAssetVersionDB, MarketSkillReviewDB
from plugins_market.models.plugin_sync import (
    PluginSyncBase, PluginSyncBinding, PluginSyncItem, PluginSyncPR, PluginSyncSource,
)
from plugins_market.routers import plugin_sync as routes
from plugins_market.services import plugin_repo_sync as entries, plugin_sync_worker as worker
from plugins_market.services.plugin_repo_sync import _stage_package
from plugins_market.services.plugin_sync_worker import _apply, _git, _manifest_roots, _merge, _run_snapshot


@pytest.fixture
def setup(tmp_path, monkeypatch):
    engine = create_engine("sqlite:///" + (tmp_path / "test.db").as_posix())
    for model in (MarketAssetDB, MarketAssetVersionDB, MarketSkillReviewDB):
        model.__table__.create(engine)
    PluginSyncBase.metadata.create_all(engine)
    sessions = sessionmaker(bind=engine, autoflush=False)
    monkeypatch.setattr(worker, "SessionLocal", sessions)
    monkeypatch.setattr(worker, "git_default_branch", lambda url: "main")
    monkeypatch.setattr(worker, "fetch_gitcode_project_id", lambda url: "")
    monkeypatch.setattr(settings, "plugin_sync_enabled", True)
    monkeypatch.setattr(settings, "plugin_sync_publisher_id", "official")
    monkeypatch.setattr(settings, "plugin_sync_publisher_name", "Official")
    monkeypatch.setattr(worker, "audit_log", Mock())
    monkeypatch.setattr(routes, "audit_log", Mock())
    monkeypatch.setattr("plugins_market.services.plugin.notify_review_admins_new_skill_submission", Mock())
    monkeypatch.setattr("plugins_market.services.plugin._enqueue_index_change_after_publish", Mock())
    storage = Mock()
    storage.upload_bytes.return_value = {"success": True}
    monkeypatch.setattr(entries, "get_storage_client", lambda: storage)
    worker.initialize()
    yield sessions, storage
    engine.dispose()


def _register_source(initial_sha="a" * 40, directories=("plugins", "extensions")):
    with worker.SessionLocal() as db:
        db.add(PluginSyncSource(
            source_key="test-source", repo="openjiuwen/agent-plugin",
            repo_url="https://gitcode.com/openJiuwen/agent-plugin.git", project_id="123",
            directories=list(directories), initial_sha=initial_sha, next_daily=worker.next_daily(),
            encrypted_secret=worker.encrypt_session_value("fixture"),
        ))
        db.commit()
    worker.initialize()
    return worker.sources()[0]


def _status():
    source, = worker.get_status()["repositories"]
    return source


def _admin_auth():
    return AuthContext(False, "admin", is_market_moderation_admin=True)


def _user_auth():
    return AuthContext(False, "user")


def test_plugin_sync_schema_and_rollback():
    sql = Path(__file__).resolve().parents[3] / "sql"
    ddl = "openjiuwen_market/DDL/plugin_sync.sql"
    baseline = (sql / "baseline" / ddl).read_text(encoding="utf-8")
    upgrade = (sql / "incremental/v0.0.2.B008" / ddl).read_text(encoding="utf-8")
    rollback = (sql / "rollback/v0.0.2.B008" / ddl).read_text(encoding="utf-8")
    assert upgrade == baseline
    assert "ALTER TABLE" not in upgrade
    for name in PluginSyncBase.metadata.tables:
        assert f"CREATE TABLE IF NOT EXISTS {name} (" in upgrade
        assert f"DROP TABLE IF EXISTS {name};" in rollback


def test_disabled_and_broken_sync_are_isolated(monkeypatch):
    # Do not load the developer's deployment configuration when importing the app.
    monkeypatch.setattr("dotenv.load_dotenv", lambda *args, **kwargs: False)
    from main import _prepare_plugin_sync, create_app

    assert not set(PluginSyncBase.metadata.tables).intersection(Base.metadata.tables)
    assert set(PluginSyncBase.metadata.tables) == {
        "plugin_sync_source", "plugin_sync_pr", "plugin_sync_binding", "plugin_sync_item",
    }
    app = create_app()
    app.dependency_overrides[require_auth] = _admin_auth
    client = TestClient(app)
    ddl = Mock(side_effect=RuntimeError("no permission to create optional tables"))
    monkeypatch.setattr(PluginSyncBase.metadata, "create_all", ddl)
    monkeypatch.setattr(worker, "SessionLocal", Mock(side_effect=AssertionError("unexpected sync database call")))
    monkeypatch.setattr(settings, "plugin_sync_enabled", False)
    assert _prepare_plugin_sync() is None
    ddl.assert_not_called()
    assert client.get("/api/v1/admin/plugin-sync/status").json() == {"enabled": False, "repositories": []}
    assert client.post("/api/v1/admin/plugin-sync?source_key=test").status_code == 409
    assert client.post("/api/v1/webhooks/gitcode").status_code == 404

    monkeypatch.setattr(settings, "plugin_sync_enabled", True)
    assert _prepare_plugin_sync() is None
    ddl.assert_called_once()
    assert client.get("/api/health").json() == {"status": "ok"}
    assert client.post("/api/v1/admin/plugin-sync?source_key=test").status_code == 503
    assert client.post("/api/v1/webhooks/gitcode").status_code == 503
    worker.SessionLocal.assert_not_called()

    ddl.side_effect = None
    monkeypatch.setattr(settings, "plugin_sync_publisher_id", "")
    assert _prepare_plugin_sync() is None
    assert client.get("/api/health").status_code == 200


def test_invalid_flags_cannot_enable_writes(monkeypatch):
    monkeypatch.setenv("MARKET_PLUGIN_SYNC_ENABLED", "typo")
    cfg = type(settings)(_env_file=None)
    assert cfg.plugin_sync_enabled is False


def test_legacy_schema_logs_migration_instructions_without_disabling_current_schema(setup, monkeypatch):
    monkeypatch.setattr("dotenv.load_dotenv", lambda *args, **kwargs: False)
    from main import _prepare_plugin_sync, logger

    sessions, _ = setup
    with sessions() as db:
        engine = db.get_bind()
    monkeypatch.setattr("main.engine", engine)
    error = Mock()
    monkeypatch.setattr(logger, "error", error)
    with engine.begin() as conn:
        conn.exec_driver_sql("CREATE TABLE plugin_sync_state (source_key TEXT PRIMARY KEY, cursor TEXT)")
    # A leftover state table does not invalidate a migrated source table.
    assert _prepare_plugin_sync() is worker
    with engine.begin() as conn:
        conn.exec_driver_sql("ALTER TABLE plugin_sync_source RENAME TO backup_source")
        conn.exec_driver_sql("CREATE TABLE plugin_sync_source AS SELECT source_key, repo, repo_url, branch, "
                             "project_id, directories, initial_sha, encrypted_secret FROM backup_source")
    with pytest.raises(worker.PluginSyncMigrationRequired, match="plugin_sync_source.*cursor.*第 8 节"):
        worker.initialize()
    assert _prepare_plugin_sync() is None
    error.assert_called_once()
    assert "《官方插件自动同步方案》第 8 节" in str(error.call_args.args[-1])


def test_idle_poll_does_not_lock_repositories(setup, monkeypatch):
    _register_source()
    lock = Mock(side_effect=AssertionError("idle source should not be locked"))
    monkeypatch.setattr(worker, "_lock", lock)
    worker.tick()
    lock.assert_not_called()


def test_admin_and_signed_events(setup):
    source = _register_source()
    client = _admin_client()
    params = {"source_key": source.key}
    with pytest.MonkeyPatch.context() as patch:
        patch.setitem(client.app.dependency_overrides, require_auth, _user_auth)
        assert client.get("/admin/plugin-sync/status").status_code == 403
        assert client.post("/admin/plugin-sync", params=params).status_code == 403
    first = client.post("/admin/plugin-sync", params=params)
    assert first.status_code == 202
    assert client.post("/admin/plugin-sync", params=params).json() == first.json()
    status = client.get("/admin/plugin-sync/status").json()
    assert set(status) == {"enabled", "repositories"}
    assert status["repositories"][0]["status"] == "queued"

    def send(project=123, secret="fixture", **kw):
        return _notify(client, "openJiuwen/agent-plugin", project, secret, **kw)

    assert send(secret="other").status_code == 401
    assert send(project=234).status_code == 403
    assert send(kind="Push Hook").json()["status"] == "ignored"
    assert send(object_kind="push").json()["status"] == "ignored"
    assert send(state="opened").json()["status"] == "ignored"
    for action in ("open", "update", "close"):
        assert send(action=action).json()["status"] == "ignored"
    assert send(branch="dev").json()["status"] == "ignored"
    assert send().status_code == 202
    assert send().json()["status"] == "duplicate"


def _write(root, version="1.0.0", system_name="demo", agent_name="demo"):
    for path, manifest in [
        (f"plugins/{agent_name}", dict(package_type="plugin", id=agent_name, version=version,
                              name="Demo", description="Demo tool", tools=[{"file": "tool.py"}])),
        (f"extensions/{system_name}/package", dict(package_type="extension",
                                         package=dict(id=f"webui.{system_name}", version=version, domain="agentserver"),
                                         display=dict(name="Report", description="Usage report"),
                                         extensions=[dict(module="tool.py", id="main", runtime="backend")]))]:
        folder = root / path
        folder.mkdir(parents=True, exist_ok=True)
        (folder / "manifest.json").write_text(json.dumps(manifest), encoding="utf-8")
        (folder / "tool.py").write_text("value = 42", encoding="utf-8")


def test_path_identity_and_version_only(setup, tmp_path, monkeypatch):
    sessions, storage = setup
    _write(tmp_path, "1.9.0")
    candidate = entries.inspect_entry(tmp_path, "extensions/demo/package")
    with sessions() as db:
        assert entries.plan_entry(db, "repo", candidate) == ("create", None, None)
        db.add(MarketAssetDB(asset_id="abc", publisher_id="official", asset_type="system-plugin",
                             name="webui.demo", display_name="Demo", publisher_name="Official"))
        db.commit()
        assert entries.plan_entry(db, "repo", candidate)[0] == "unbound_asset"
        db.add(PluginSyncBinding(source_key="repo", source_path=candidate.path, asset_id="abc"))
        db.add(MarketAssetVersionDB(
            asset_id="abc", version="1.9.0", version_id="v1", publish_result="pending_moderation",
        ))
        db.commit()
        assert entries.plan_entry(db, "another", candidate)[0] == "unbound_asset"
        assert entries.plan_entry(db, "repo", candidate) == ("same_version", "abc", "1.9.0")
        _write(tmp_path, "1.10.0")
        assert entries.plan_entry(db, "repo", entries.inspect_entry(tmp_path, candidate.path))[0] == "upgrade"
        _write(tmp_path, "1.8.0")
        assert entries.plan_entry(db, "repo", entries.inspect_entry(tmp_path, candidate.path))[0] == "rollback"
        monkeypatch.setattr(settings, "plugin_sync_publisher_id", "other")
        assert entries.plan_entry(db, "repo", candidate)[0] == "binding_conflict"
    storage.upload_bytes.assert_not_called()


def test_agent_sync_and_version_logs(setup, tmp_path, monkeypatch):
    sessions, storage = setup
    _write(tmp_path)
    path = "plugins/demo"
    assert entries.inspect_entry(tmp_path, path) == entries.Candidate(path, "agent-plugin", "demo", "1.0.0")
    monkeypatch.setattr(worker, "logger", Mock())
    report = worker.Report()
    source = _register_source()
    _apply(tmp_path, source, 7, "a" * 40, [path], report, lambda: None)
    assert report.counts == {"submitted": 1} and report.identified == {"agent-plugin": 1}
    details = worker.logger.info.call_args.kwargs
    assert details == dict(
        repo=source.repo, pr=7, commit_id="a" * 40, source_path=path, plugin_type="agent-plugin",
        plugin_id="demo", source_version="1.0.0", hub_version="-", action="create", result="submitted",
    )
    with sessions() as db:
        assert db.query(MarketAssetDB).one().asset_type == "agent-plugin"
        assert db.query(PluginSyncBinding).one().source_path == path
        assert db.query(MarketAssetVersionDB).one().publish_result == "pending_moderation"
    uploads = storage.upload_bytes.call_count
    _apply(tmp_path, source, 8, "b" * 40, [path], report, lambda: None)
    details = worker.logger.info.call_args.kwargs
    assert details["result"] == "same_version" and details["source_version"] == details["hub_version"] == "1.0.0"
    assert storage.upload_bytes.call_count == uploads
    _write(tmp_path, "1.1.0")
    _apply(tmp_path, source, 9, "c" * 40, [path], report, lambda: None)
    details = worker.logger.info.call_args.kwargs
    assert details["action"] == "upgrade" and details["result"] == "submitted"
    assert details["source_version"] == "1.1.0" and details["hub_version"] == "1.0.0"
    with sessions() as db:
        assert db.query(MarketAssetDB).count() == 1 and db.query(MarketAssetVersionDB).count() == 2


def test_merge_daily_recovery_and_skip_before_packaging(setup, local_plugin_repo, monkeypatch):
    sessions, _ = setup
    repo, git, merge = local_plugin_repo
    # Agent and system plugins go to manual moderation even with automated checks enabled.
    monkeypatch.setattr(settings, "skill_review_enabled", True)
    monkeypatch.setattr(settings, "package_scan_enabled", True)

    def change(iid, version):
        git("checkout", "-b", f"topic{iid}")
        _write(repo, version)
        (repo / "extensions/demo/package/tool.py").write_text(f"value = {iid}", encoding="utf-8")
        merge(iid)

    git("commit", "--allow-empty", "-m", "baseline")
    key = _register_source(git("rev-parse", "HEAD")).key
    change(1, "1.0.0")
    worker.enqueue("webhook", source_key=key, iid=1, head=git("rev-parse", "HEAD^2"))
    worker.tick()
    status = _status()
    assert status["status"] == "success"
    assert status["report"]["counts"] == {"submitted": 2}, status
    with sessions() as db:
        paths = {"extensions/demo/package", "plugins/demo"}
        assert {item.source_path for item in db.query(PluginSyncItem)} == paths
        assert {item.source_path for item in db.query(PluginSyncBinding)} == paths
        assert {asset.asset_type for asset in db.query(MarketAssetDB)} == {"system-plugin", "agent-plugin"}
        assert db.query(MarketAssetVersionDB).count() == 2
    change(2, "1.0.0")
    with monkeypatch.context() as patch:
        stage = Mock(side_effect=AssertionError("same version packaged"))
        patch.setattr(entries, "_stage_package", stage)
        worker.enqueue("manual", source_key=key)
        worker.tick()
        assert _status()["report"]["counts"]["same_version"] == 2
        stage.assert_not_called()
    change(3, "1.0.1")
    with sessions() as db:
        state = db.get(PluginSyncSource, key)
        state.next_daily = 0
        db.commit()
    worker.tick()
    assert _status()["report"]["counts"] == {"submitted": 2}
    with sessions() as db:
        assert db.query(MarketAssetDB).count() == 2
        assert [v.publish_result for v in db.query(MarketAssetVersionDB)] == ["pending_moderation"] * 4
        assert db.query(MarketSkillReviewDB).count() == 0
    git("commit", "--allow-empty", "-m", "direct push")
    worker.enqueue("webhook", source_key=key)
    worker.tick()
    assert _status()["report"]["counts"]["unverified_commit"] == 1


def test_partial_failure_replays_only_failed_directory(setup, tmp_path, monkeypatch):
    sessions, storage = setup
    _write(tmp_path)
    _write(tmp_path, system_name="other")
    baseline, first, second = "a" * 40, "b" * 40, "c" * 40
    lines = [f"{first} {baseline} {'d' * 40}\t!10 demo", f"{second} {first} {'e' * 40}\t!11 other"]
    key = _register_source(baseline).key
    monkeypatch.setattr(worker, "_history", lambda *_: (tmp_path, second, lines))

    def git(repo, command, *args):
        assert command != "ls-tree"
        if command == "diff":
            if first in args:
                return "M\0extensions/demo/package/tool.py\0M\0plugins/demo/tool.py\0"
            return "M\0extensions/other/package/tool.py\0"
        return ""

    monkeypatch.setattr(worker, "_git", git)
    storage.upload_bytes.return_value = {"success": False}
    original = worker.import_entry

    def upload(db, repo, item, entry, renew):
        if item.iid == 11 or entry.kind == "agent-plugin":
            storage.upload_bytes.return_value = {"success": True}
        return original(db, repo, item, entry, renew)

    importer = Mock(side_effect=upload)
    monkeypatch.setattr(worker, "import_entry", importer)
    worker.enqueue("webhook", source_key=key)
    worker.tick()
    assert _status()["report"]["counts"] == {"failed": 1, "submitted": 2}
    with sessions() as db:
        assert db.get(PluginSyncSource, key).cursor == baseline
        assert db.get(PluginSyncPR, (key, 11)).status == "processed"
    importer.reset_mock()
    worker.enqueue("webhook", source_key=key)
    worker.tick()
    assert _status()["report"]["counts"] == {"submitted": 1}
    importer.assert_called_once()
    with sessions() as db:
        assert db.get(PluginSyncSource, key).cursor == second
        assert db.query(MarketAssetVersionDB).count() == 3


def test_merge_evidence_and_lease_fencing(setup, monkeypatch):
    sessions, storage = setup
    key = _register_source().key
    head = "b" * 40
    line = f"{head} {'a' * 40} {'c' * 40}\t!42 merge"
    assert _merge(f"{head} {'a' * 40}\t!42 squash") is None
    worker.enqueue("webhook", source_key=key, iid=42, head="d" * 40)
    monkeypatch.setattr(worker, "_history", lambda *_: (None, head, [line]))
    worker.tick()
    assert _status()["report"]["counts"] == {"merge_mismatch": 1}

    def takeover(cursor, report, renew, config):
        with sessions() as db:
            db.get(PluginSyncSource, key).owner = "another-worker"
            db.commit()
        report.checkpoint = head
        renew()

    worker.enqueue("webhook", source_key=key)
    monkeypatch.setattr(worker, "_run_webhook", takeover)
    worker.tick()
    with sessions() as db:
        state = db.get(PluginSyncSource, key)
        assert state.owner == "another-worker" and state.cursor == "a" * 40
    storage.upload_bytes.assert_not_called()


def test_malformed_manifest_and_path_do_not_block_siblings(setup, tmp_path):
    _write(tmp_path)
    (tmp_path / "plugins/demo/manifest.json").write_text('{"package_type":[]}', encoding="utf-8")
    report = worker.Report()
    _apply(tmp_path, _register_source(), 7, "a" * 40,
           ["plugins/demo", "plugins/..", "extensions/demo/package"], report, lambda: None)
    assert report.counts == {"invalid_manifest": 1, "invalid_manifest_or_path": 1, "submitted": 1}
    assert report.retry_count == 1  # The unsafe path is not a manifest warning.
    paths = ["extensions/demo/build.py", "plugins/demo/a", "plugins/demo/b"]
    assert entries.changed_roots(tmp_path, paths) == ["plugins/demo"]


def test_stored_source_requires_baseline_or_cursor(setup):
    with pytest.raises(ValueError, match="initial_sha"):
        _register_source(initial_sha="")


def test_new_directory_cannot_adopt_asset_created_during_staging(setup, tmp_path, monkeypatch):
    sessions, storage = setup
    _write(tmp_path)

    def stage(entry, dest):
        _stage_package(entry, dest)
        with sessions() as db:
            db.add(MarketAssetDB(asset_id="other", publisher_id="official", asset_type="system-plugin",
                                 name="webui.demo", display_name="Demo", publisher_name="Official"))
            db.commit()

    monkeypatch.setattr(entries, "_stage_package", stage)
    _register_source()
    report = worker.Report()
    _apply(tmp_path, worker.sources()[0], 1, "a" * 40, ["extensions/demo/package"], report, lambda: None)
    assert report.counts == {"failed": 1}
    storage.upload_bytes.assert_not_called()
    with sessions() as db:
        assert db.query(PluginSyncBinding).count() == db.query(MarketAssetVersionDB).count() == 0
        assert db.query(PluginSyncItem).one().reason == "plugin_name_exists"


def _admin_client():
    app = FastAPI()
    app.state.plugin_sync_worker = worker
    app.include_router(routes.router)
    app.dependency_overrides[require_auth] = _admin_auth
    return TestClient(app)


def _notify(client, name, project, secret, iid=42, branch="main", *, action="merge", state="merged",
            kind="Merge Request Hook", object_kind="merge_request"):
    body = json.dumps({"object_kind": object_kind, "object_attributes": {
        "action": action, "state": state, "target_branch": branch, "iid": iid,
        "target_project_id": project, "target": {"path_with_namespace": name},
    }}).encode()
    return client.post("/webhooks/gitcode", content=body, headers={
        "X-GitCode-Event": kind,
        "X-GitCode-Signature-256": "sha256=" + hmac.new(secret.encode(), body, hashlib.sha256).hexdigest(),
    })


def _init_repo(repo):
    repo.mkdir()

    def git(*args):
        return subprocess.check_output(["git", "-c", "user.name=Test", "-c", "user.email=test@example.org",
                                        "-c", "commit.gpgsign=false", *args], cwd=repo, text=True).strip()

    def merge(iid):
        git("add", ".")
        git("commit", "-m", "plugin change")
        git("checkout", "main")
        git("merge", "--no-ff", f"topic{iid}", "-m", f"!{iid} merge")

    git("init", "-b", "main")
    return git, merge


@pytest.fixture
def local_clone(monkeypatch):
    clone = Mock()
    monkeypatch.setattr(worker, "_git_clone_at_ref", clone)
    return clone


@pytest.fixture
def local_plugin_repo(tmp_path, local_clone):
    repo = tmp_path / "source"
    git, merge = _init_repo(repo)

    def clone(*, dest, **kwargs):
        shutil.copytree(repo, dest)
        return git("rev-parse", "HEAD")

    local_clone.side_effect = clone
    return repo, git, merge


def test_scan_fills_and_verifies_project_id_without_enabling_webhook(setup, monkeypatch, local_plugin_repo):
    repo, git, _ = local_plugin_repo
    _write(repo)
    git("add", ".")
    git("commit", "-m", "plugins")
    client = _admin_client()
    url = "https://gitcode.com/team/fork.git"
    lookup = Mock(return_value="12345678")
    monkeypatch.setattr(worker, "fetch_gitcode_project_id", lookup)
    scan = client.post("/admin/plugin-sync/discover", json={"repo_url": url}).json()
    assert scan["project_id"] == "12345678" and len(scan["roots"]) == 2
    lookup.assert_called_once_with(url)
    body = {"repo_url": url, "head": scan["head"]}
    assert client.put("/admin/plugin-sync/sources", json={**body, "project_id": "999"}).status_code == 409
    response = client.put("/admin/plugin-sync/sources", json=body)
    assert response.status_code == 200
    status = _status()
    assert status["project_id"] == "12345678" and not status["webhook_configured"]
    body.update(**response.json(), webhook_secret="fixture")
    lookup.return_value = "8888"
    assert client.put("/admin/plugin-sync/sources", json=body).status_code == 409
    lookup.return_value = ""  # An unavailable page must not drop an existing binding.
    assert client.put("/admin/plugin-sync/sources", json=body).status_code == 200
    assert _notify(client, "team/fork", 12345678, "fixture").status_code == 202


def test_default_and_custom_branch_for_discovery_sync_and_webhook(setup, monkeypatch, local_plugin_repo):
    repo, git, _ = local_plugin_repo
    git("branch", "-m", "trunk")
    _write(repo)
    git("add", ".")
    git("commit", "-m", "base")
    git("checkout", "-b", "release/v2")
    _write(repo, system_name="second")
    git("add", ".")
    git("commit", "-m", "release")
    git("checkout", "trunk")
    monkeypatch.setattr(worker, "git_default_branch", lambda url: git("branch", "--show-current"))

    def clone(*, ref, dest, **kwargs):
        assert ref in {"refs/heads/trunk", "refs/heads/release/v2"}
        git("clone", "--quiet", "--no-local", "--branch", ref.removeprefix("refs/heads/"), str(repo), str(dest))
        return git("rev-parse", ref)

    def merge_without_plugins(branch, iid):
        topic = f"topic{iid}"
        git("checkout", "-b", topic, branch)
        git("commit", "--allow-empty", "-m", "no plugin changes")
        git("checkout", branch)
        git("merge", "--no-ff", topic, "-m", f"!{iid} merge")

    monkeypatch.setattr(worker, "_git_clone_at_ref", clone)
    client = _admin_client()
    body = {"repo_url": "https://gitcode.com/team/test.git"}
    scan = client.post("/admin/plugin-sync/discover", json=body).json()
    assert scan["branch"] == "trunk" and len(scan["roots"]) == 2
    body.update(head=scan["head"], project_id="82", webhook_secret="fixture")
    source = client.put("/admin/plugin-sync/sources", json=body).json()
    assert _notify(client, "team/test", 82, "fixture").json() == {"status": "ignored"}
    merge_without_plugins("trunk", 42)
    assert _notify(client, "team/test", 82, "fixture", branch="trunk").status_code == 202
    worker.tick()
    assert _status()["report"]["counts"] == {"no_changes": 1}
    assert client.post("/admin/plugin-sync", params=source).status_code == 202
    worker.tick()
    assert _status()["report"]["counts"] == {"submitted": 2}
    assert _status()["cursor"] == git("rev-parse", "trunk")
    branch = "release/v2"
    scan = client.post("/admin/plugin-sync/discover", json={"repo_url": body["repo_url"], "branch": branch}).json()
    assert scan["branch"] == branch and len(scan["roots"]) == 3
    body.update(**source, head=scan["head"], branch=branch)
    assert client.put("/admin/plugin-sync/sources", json=body).status_code == 200
    status = _status()
    assert status["branch"] == branch and status["cursor"] is None and status["initial_sha"] == scan["head"]
    assert _notify(client, "team/test", 82, "fixture", 43, "trunk").json() == {"status": "ignored"}
    merge_without_plugins(branch, 43)
    assert _notify(client, "team/test", 82, "fixture", 43, branch).status_code == 202
    worker.tick()
    assert _status()["report"]["counts"] == {"no_changes": 1}
    assert client.post("/admin/plugin-sync", params=source).status_code == 202
    worker.tick()
    assert _status()["report"]["counts"] == {"submitted": 1, "same_version": 2}
    assert _status()["cursor"] == git("rev-parse", branch)


def test_manual_and_daily_reconcile_latest_versions_without_git_history(
        setup, monkeypatch, local_plugin_repo, local_clone):
    sessions, storage = setup
    repo, git, merge = local_plugin_repo
    _write(repo)
    _write(repo, system_name="outside")
    git("add", ".")
    git("commit", "-m", "existing plugins")
    client = _admin_client()
    body = {"repo_url": "https://gitcode.com/org/first.git", "head": git("rev-parse", "HEAD"),
            "directories": ["plugins", "extensions/demo"]}
    saved = client.put("/admin/plugin-sync/sources", json=body)
    assert saved.status_code == 200, saved.text
    storage.upload_bytes.assert_not_called()
    local_clone.reset_mock()
    commands = Mock(wraps=_git)
    monkeypatch.setattr(worker, "_git", commands)
    history = Mock(side_effect=AssertionError("unexpected history"))
    monkeypatch.setattr(worker, "_history", history)
    plan = Mock(wraps=worker.plan_entry)
    monkeypatch.setattr(worker, "plan_entry", plan)

    def run(trigger):
        if trigger == "daily":
            with sessions() as db:
                db.get(PluginSyncSource, saved.json()["source_key"]).next_daily = 0
                db.commit()
        else:
            assert client.post("/admin/plugin-sync", params=saved.json()).status_code == 202
        worker.tick()
        status = _status()
        assert status["trigger"] == trigger
        return status

    assert run("manual")["report"]["counts"] == {"submitted": 2}
    uploads = storage.upload_bytes.call_count
    assert run("manual")["report"]["counts"] == {"same_version": 2}
    assert plan.call_count == 4 and storage.upload_bytes.call_count == uploads
    with sessions() as db:
        assert db.query(PluginSyncItem).filter_by(status="submitted").count() == 2
        assert {b.source_path for b in db.query(PluginSyncBinding)} == {"extensions/demo/package", "plugins/demo"}

    for iid in (1, 2):
        git("checkout", "-b", f"topic{iid}")
        _write(repo, version=f"1.0.{iid}")
        merge(iid)
    latest = git("rev-parse", "HEAD")
    result = run("daily")
    assert result["cursor"] == latest and result["report"]["counts"] == {"submitted": 2}
    with sessions() as db:
        assert db.query(MarketAssetVersionDB).count() == 4
        assert {item.version for item in db.query(PluginSyncItem)} == {"1.0.0", "1.0.2"}
        assert db.query(PluginSyncPR).count() == 0
    body.update(saved.json(), head=latest, directories=["extensions", "plugins"])
    assert client.put("/admin/plugin-sync/sources", json=body).status_code == 200
    assert run("daily")["report"]["counts"] == {"submitted": 1, "same_version": 2}
    uploads = storage.upload_bytes.call_count
    _write(repo, version="1.0.1")
    git("add", ".")
    git("commit", "-m", "older version")
    result = run("manual")
    assert result["report"]["counts"] == {"rollback": 2, "same_version": 1}
    assert result["cursor"] == git("rev-parse", "HEAD") and storage.upload_bytes.call_count == uploads
    assert result["status"] == "success" and len(result["report"]["issues"]) == 2
    assert local_clone.called and all(call.kwargs["depth"] == 1 for call in local_clone.call_args_list)
    assert {call.args[1] for call in commands.call_args_list} == {"ls-tree"}
    history.assert_not_called()


@pytest.mark.parametrize("defect,reason", [
    ("short", "invalid_version"), ("missing", "invalid_version"),
    ("broken-json", "invalid_manifest"), ("older", "rollback"),
])
def test_bad_source_is_skipped_and_fixed_by_next_webhook(
        setup, monkeypatch, local_plugin_repo, defect, reason):
    sessions, storage = setup
    repo, git, merge = local_plugin_repo
    git("commit", "--allow-empty", "-m", "before")
    _register_source(git("rev-parse", "HEAD"))
    full_scan = Mock(side_effect=AssertionError("unexpected full scan"))
    monkeypatch.setattr(worker, "_manifest_roots", full_scan)
    client = _admin_client()

    def deliver(iid):
        merge(iid)
        assert _notify(client, "openJiuwen/agent-plugin", 123, "fixture", iid).status_code == 202
        worker.tick()
        state = _status()
        assert state["trigger"] == "webhook" and state["status"] == "success"
        assert state["cursor"] == git("rev-parse", "HEAD")
        with sessions() as db:
            assert db.get(PluginSyncPR, (state["source_key"], iid)).status == "processed"
        return state["report"]

    git("checkout", "-b", "topic1")
    _write(repo)
    assert deliver(1)["counts"] == {"submitted": 2}
    uploads = storage.upload_bytes.call_count
    git("checkout", "-b", "topic2")
    _write(repo, "0.9.0" if defect == "older" else "1.0")
    paths = ("plugins/demo", "extensions/demo/package")
    for path in paths:
        manifest = repo / path / "manifest.json"
        if defect == "missing":
            data = json.loads(manifest.read_text(encoding="utf-8"))
            data.get("package", data).pop("version")
            manifest.write_text(json.dumps(data), encoding="utf-8")
        elif defect == "broken-json":
            manifest.write_text("{", encoding="utf-8")
    warning = deliver(2)
    assert warning["counts"] == {reason: 2}
    assert {(x["path"], x["reason"]) for x in warning["issues"]} == {(p, reason) for p in paths}
    assert storage.upload_bytes.call_count == uploads
    assert _notify(client, "openJiuwen/agent-plugin", 123, "fixture", 2).json()["status"] == "duplicate"
    git("checkout", "-b", "topic3")
    _write(repo, "1.0.1")
    fixed = deliver(3)
    assert fixed["counts"] == {"submitted": 2} and not fixed["issues"]
    with sessions() as db:
        assert db.query(PluginSyncItem).filter_by(iid=2, status=reason).count() == 2
        assert db.query(MarketAssetVersionDB).count() == 4
        assert db.query(MarketAssetVersionDB).filter_by(version="1.0.1", moderation_status="PENDING").count() == 2
    full_scan.assert_not_called()


def test_next_webhook_retries_failed_merge_from_commit_cursor(setup, monkeypatch, local_plugin_repo):
    sessions, _ = setup
    repo, git, merge = local_plugin_repo
    git("commit", "--allow-empty", "-m", "before")
    base = git("rev-parse", "HEAD")
    _register_source(base)
    full_scan = Mock(side_effect=AssertionError("unexpected full scan"))
    monkeypatch.setattr(worker, "_manifest_roots", full_scan)
    client = _admin_client()
    git("checkout", "-b", "topic28")
    _write(repo)
    merge(28)
    failed_sha = git("rev-parse", "HEAD")
    with monkeypatch.context() as patch:
        patch.setattr(worker, "import_entry", Mock(side_effect=ValueError("upload_failed")))
        assert _notify(client, "openJiuwen/agent-plugin", 123, "fixture", 28).status_code == 202
        worker.tick()
        status = _status()
        assert status["cursor"] == base and status["report"]["counts"] == {"failed": 2}
    # Git history, including a missed notification, determines the order, not the PR numbers.
    for iid, name in [(42, "missed"), (11, "last")]:
        git("checkout", "-b", f"topic{iid}")
        _write(repo, system_name=name)
        merge(iid)
    assert _notify(client, "openJiuwen/agent-plugin", 123, "fixture", 11).status_code == 202
    importer = Mock(wraps=worker.import_entry)
    monkeypatch.setattr(worker, "import_entry", importer)
    worker.tick()
    status = _status()
    assert status["cursor"] == git("rev-parse", "HEAD") and status["report"]["counts"] == {"submitted": 4}
    assert [call.args[3].name for call in importer.call_args_list] == [
        "webui.demo", "demo", "webui.missed", "webui.last"]
    with sessions() as db:
        first = db.get(PluginSyncPR, (status["source_key"], 28))
        assert first.merge_sha == failed_sha and first.status == "processed"
        assert db.query(PluginSyncBinding).count() == 4
    full_scan.assert_not_called()


def test_daily_repairs_failed_webhook_without_replaying_prs(setup, monkeypatch, local_plugin_repo):
    sessions, _ = setup
    repo, git, merge = local_plugin_repo
    git("commit", "--allow-empty", "-m", "baseline")
    base = git("rev-parse", "HEAD")
    _register_source(base)
    source = worker.sources()[0]
    for iid, name in [(1, "demo"), (2, "second")]:
        git("checkout", "-b", f"topic{iid}")
        _write(repo, system_name=name)
        merge(iid)
    head = git("rev-parse", "HEAD")
    original = worker.import_entry
    calls = []

    def fail_demo(db, repo, item, entry, renew):
        calls.append(entry.name)
        if entry.name == "webui.demo":
            raise ValueError("upload_failed")
        original(db, repo, item, entry, renew)

    monkeypatch.setattr(worker, "import_entry", fail_demo)
    worker.enqueue("webhook", source_key=source.key, iid=2, head=git("rev-parse", "HEAD^2"))
    worker.tick()
    status = _status()
    assert status["cursor"] == base and status["report"]["counts"] == {"submitted": 2, "failed": 1}
    history = Mock(side_effect=AssertionError("unexpected history"))
    monkeypatch.setattr(worker, "_history", history)
    worker.enqueue("manual", source_key=source.key)
    worker.tick()
    status = _status()
    assert status["cursor"] == base and status["report"]["counts"] == {"same_version": 2, "failed": 1}
    with sessions() as db:
        assert db.get(PluginSyncPR, (source.key, 1)).status == "retry"
        db.get(PluginSyncSource, source.key).next_daily = 0
        db.commit()
    importer = Mock(wraps=original)
    monkeypatch.setattr(worker, "import_entry", importer)
    worker.tick()
    status = _status()
    assert status["trigger"] == "daily" and status["cursor"] == head
    assert status["report"]["counts"] == {"same_version": 2, "submitted": 1}
    assert calls == ["webui.demo", "demo", "webui.second", "webui.demo"]
    importer.assert_called_once()
    history.assert_not_called()
    with sessions() as db:
        assert db.get(PluginSyncPR, (source.key, 1)).status == "superseded"
        assert db.get(PluginSyncPR, (source.key, 2)).status == "processed"
        assert db.query(PluginSyncBinding).count() == 3


def test_webhook_during_full_sync_runs_after_captured_head(setup, monkeypatch, local_plugin_repo):
    sessions, _ = setup
    repo, git, merge = local_plugin_repo
    _write(repo)
    git("add", ".")
    git("commit", "-m", "snapshot")
    base = git("rev-parse", "HEAD")
    _register_source(base)
    source = worker.sources()[0]

    def incoming(*args):
        git("checkout", "-b", "topic7")
        _write(repo, version="1.1.0")
        merge(7)
        worker.enqueue("webhook", source_key=source.key, iid=7, head=git("rev-parse", "HEAD^2"))
        return _manifest_roots(*args)

    monkeypatch.setattr(worker, "_manifest_roots", incoming)
    worker.enqueue("manual", source_key=source.key)
    worker.tick()
    status = _status()
    assert status["cursor"] == base and status["trigger"] == "webhook" and status["status"] == "queued"
    with sessions() as db:
        assert db.get(PluginSyncPR, (source.key, 7)).status == "pending"
    full_scan = Mock(side_effect=AssertionError("unexpected full scan"))
    monkeypatch.setattr(worker, "_manifest_roots", full_scan)
    worker.tick()
    status = _status()
    assert status["cursor"] == git("rev-parse", "HEAD") and status["report"]["counts"] == {"submitted": 2}
    with sessions() as db:
        assert db.get(PluginSyncPR, (source.key, 7)).status == "processed"
        assert db.query(MarketAssetVersionDB).count() == 4


def test_one_repo_syncs_both_selected_directories_only(setup, monkeypatch, local_plugin_repo):
    sessions, storage = setup
    repo, git, merge = local_plugin_repo
    for name in ("alpha", "beta", "outside"):
        _write(repo, system_name=name)
    (repo / "plugins/deep").mkdir()
    (repo / "extensions/beta").rename(repo / "plugins/deep/beta")
    (repo / "extensions/outside").rename(repo / "plugins-extra")
    git("add", ".")
    git("commit", "-m", "baseline")
    client = _admin_client()
    body = {"repo_url": "https://gitcode.com/org/one.git"}
    scan = client.post("/admin/plugin-sync/discover", json=body).json()
    selected = {"extensions/alpha/package", "plugins/deep/beta/package", "plugins/demo"}
    assert set(scan["roots"]) == selected | {"plugins-extra/package"}
    response = client.put("/admin/plugin-sync/sources", json={
        **body, "head": scan["head"], "directories": ["plugins", "extensions"],
    })
    assert response.status_code == 200, response.text
    worker.initialize()
    status = client.get("/admin/plugin-sync/status").json()["repositories"][0]
    assert status["directories"] == ["extensions", "plugins"] and not status["webhook_configured"]

    def run(trigger="webhook"):
        worker.enqueue(trigger, source_key=response.json()["source_key"])
        worker.tick()
        return client.get("/admin/plugin-sync/status").json()["repositories"][0]

    assert run("manual")["report"]["counts"] == {"submitted": 3}
    uploads = storage.upload_bytes.call_count
    full_scan = Mock(side_effect=AssertionError("unexpected full scan"))
    monkeypatch.setattr(worker, "_manifest_roots", full_scan)
    git("checkout", "-b", "topic1")
    for path in scan["roots"]:
        (repo / path / "tool.py").write_text("value = 43", encoding="utf-8")
    merge(1)
    assert run()["report"]["counts"] == {"same_version": 3}
    assert storage.upload_bytes.call_count == uploads
    with sessions() as db:
        assert {b.source_path for b in db.query(PluginSyncBinding)} == selected
        assert {asset.name for asset in db.query(MarketAssetDB)} == {"webui.alpha", "webui.beta", "demo"}
        assert db.query(PluginSyncItem).count() == 6
    git("checkout", "-b", "topic2")
    (repo / "plugins-extra/package/tool.py").write_text("value = 44", encoding="utf-8")
    merge(2)
    result = run()
    assert result["report"]["counts"] == {"no_changes": 1}
    assert result["cursor"] == git("rev-parse", "HEAD")
    assert storage.upload_bytes.call_count == uploads


def test_selected_scope_follows_moves_without_republishing(setup, local_plugin_repo):
    sessions, storage = setup
    repo, git, merge = local_plugin_repo
    _write(repo)
    git("add", ".")
    git("commit", "-m", "baseline")
    source = _register_source(git("rev-parse", "HEAD"))

    def run(trigger):
        worker.enqueue(trigger, source_key=source.key)
        worker.tick()
        return _status()["report"]["counts"]

    assert run("manual") == {"submitted": 2}
    old = "extensions/demo/package"
    with sessions() as db:
        original = db.get(PluginSyncBinding, (source.key, old)).asset_id
    storage.upload_bytes.reset_mock()
    for iid, trigger in enumerate(("webhook", "manual", "daily"), 1):
        git("checkout", "-b", f"topic{iid}")
        dest = f"plugins/renamed-{iid}" if iid != 2 else "extensions/moved"
        (repo / dest).parent.mkdir(parents=True, exist_ok=True)
        (repo / old).rename(repo / dest)
        merge(iid)
        assert run(trigger) == {"same_version": 1 if trigger == "webhook" else 2}
        with sessions() as db:
            assert db.get(PluginSyncBinding, (source.key, old)) is None
            assert db.get(PluginSyncBinding, (source.key, dest)).asset_id == original
        old = dest
    storage.upload_bytes.assert_not_called()


def test_missing_cursor_keeps_progress_until_full_sync(setup, local_plugin_repo, local_clone):
    sessions, storage = setup
    repo, git, _ = local_plugin_repo
    _write(repo)
    git("add", ".")
    git("commit", "-m", "new branch history")
    source = _register_source()
    with sessions() as db:
        db.get(PluginSyncSource, source.key).cursor = "b" * 40
        db.commit()
    worker.enqueue("webhook", source_key=source.key, iid=1)
    worker.tick()
    failed = _status()
    assert failed["status"] == "failed" and failed["cursor"] == "b" * 40
    assert failed["report"]["issues"] == [{"path": "HEAD", "reason": "cursor_not_on_branch"}]
    assert [call.kwargs["depth"] for call in local_clone.call_args_list] == [128, 1024, 8192]
    worker.tick()
    assert local_clone.call_count == 3
    storage.upload_bytes.assert_not_called()
    worker.enqueue("manual", source_key=source.key)
    worker.tick()
    assert _status()["cursor"] == git("rev-parse", "HEAD")
    assert _status()["report"]["counts"] == {"submitted": 2}
    with sessions() as db:
        assert db.get(PluginSyncPR, (source.key, 1)).status == "superseded"


def test_discovery_and_multi_repo_sync(setup, monkeypatch, tmp_path):
    sessions, storage = setup
    worker.initialize()
    client = _admin_client()
    assert client.get("/admin/plugin-sync/status").json()["repositories"] == []
    trees, repos, heads = {}, {}, {}

    def clone(*, repo_url, dest, ref, **kwargs):
        assert ref == "refs/heads/main"
        shutil.copytree(trees[repo_url], dest)
        return heads[repo_url]

    monkeypatch.setattr(worker, "_git_clone_at_ref", clone)
    saved = []
    for name in ("first", "second"):
        url = f"https://gitcode.com/team/{name}.git"
        repo = trees[url] = tmp_path / name
        git, merge = repos[url] = _init_repo(repo)
        _write(repo, system_name=name, agent_name=name)
        _write(repo, system_name="ignored", agent_name=name)
        root = repo / "custom/group/one/deep/package"
        root.parent.mkdir(parents=True)
        (repo / f"extensions/{name}/package").rename(root)
        (repo / "custom/readme.md").write_text("docs", encoding="utf-8")
        (repo / "custom/manifest.json").write_text('{"name":"ordinary web app"}', encoding="utf-8")
        git("add", ".")
        git("commit", "-m", "initial plugins")
        heads[url] = git("rev-parse", "HEAD")
        response = client.post("/admin/plugin-sync/discover", json={"repo_url": url})
        assert response.status_code == 200, response.text
        scan = response.json()
        assert scan["roots"] == ["custom/group/one/deep/package", "extensions/ignored/package", f"plugins/{name}"]
        body = {"repo_url": url, "head": scan["head"], "directories": ["plugins", "custom/group", "custom"]}
        assert client.put("/admin/plugin-sync/sources", json={**body, "initial_sha": "a" * 40}).status_code == 422
        assert client.put("/admin/plugin-sync/sources", json={**body, "directories": ["missing"]}).status_code == 422
        assert client.put("/admin/plugin-sync/sources", json={**body, "head": "f" * 40}).status_code == 409
        response = client.put("/admin/plugin-sync/sources", json=body)
        assert response.status_code == 200, response.text
        saved.append({**body, **response.json()})
        assert client.put("/admin/plugin-sync/sources", json=body).status_code == 409
    # No IDs or secrets are needed for discovery, manual sync or daily checks.
    worker.initialize()
    status = client.get("/admin/plugin-sync/status").json()["repositories"]
    assert len(status) == 2
    assert all(s["directories"] == ["custom", "plugins"] and not s["webhook_configured"] for s in status)
    assert _notify(client, "team/first", 81, "not-configured").status_code == 401
    assert client.post("/admin/plugin-sync?source_key=unknown").status_code == 404
    assert client.post("/admin/plugin-sync", params={"source_key": saved[0]["source_key"]}).status_code == 202
    worker.tick()
    status = worker.get_status()["repositories"]
    assert status[0]["report"]["counts"] == {"submitted": 2} and status[1]["report"] is None
    assert status[0]["cursor"] == heads[saved[0]["repo_url"]]

    for i, cfg in enumerate(saved):
        cfg["project_id"] = str(81 + i)
        response = client.put("/admin/plugin-sync/sources", json={**cfg, "webhook_secret": f"fixture-{i}"})
        assert response.status_code == 200 and response.json()["source_key"] == cfg["source_key"]
        assert client.put("/admin/plugin-sync/sources", json=cfg).status_code == 200
    assert "fixture-" not in client.get("/admin/plugin-sync/status").text
    with sessions() as db:
        assert all(row.encrypted_secret and "fixture-" not in row.encrypted_secret
                   for row in db.query(PluginSyncSource).all())
    worker.initialize()
    # Saving credentials and restarting must preserve each repository's progress and schedule.
    for before, after in zip(status, worker.get_status()["repositories"], strict=True):
        for field in ("source_key", "cursor", "status", "next_daily", "report"):
            assert after[field] == before[field]
    assert _notify(client, "team/second", 82, "fixture-0").status_code == 403
    assert _notify(client, "team/second", 81, "fixture-0").status_code == 403
    for i, name in enumerate(("first", "second")):
        url = saved[i]["repo_url"]
        git, merge = repos[url]
        git("checkout", "-b", "topic42")
        for path in ("custom/group/one/deep/package", f"plugins/{name}"):
            (trees[url] / path / "tool.py").write_text("value = 43", encoding="utf-8")
        merge(42)
        heads[url] = git("rev-parse", "HEAD")
        assert _notify(client, "team/" + name, 81 + i, f"fixture-{i}").status_code == 202
        assert _notify(client, "team/" + name, 81 + i, f"fixture-{i}").json() == {"status": "duplicate"}
    # The first repo is temporarily unavailable. Its PR and cursor must not affect the second.
    first_url = saved[0]["repo_url"]
    with monkeypatch.context() as patch:
        def fail_first(**kwargs):
            if kwargs["repo_url"] == first_url:
                raise OSError("offline")
            return clone(**kwargs)
        patch.setattr(worker, "_git_clone_at_ref", fail_first)
        worker.tick()
    first, second = worker.get_status()["repositories"]
    assert first["status"] == "failed" and first["cursor"] == saved[0]["head"]
    assert second["report"]["counts"] == {"submitted": 2} and second["cursor"] == heads[saved[1]["repo_url"]]
    with sessions() as db:
        db.get(PluginSyncSource, saved[0]["source_key"]).next_daily = 0
        db.commit()
    worker.tick()
    with sessions() as db:
        assert {asset.name for asset in db.query(MarketAssetDB)} == {"webui.first", "webui.second", "first", "second"}
        assert db.query(PluginSyncBinding).count() == db.query(PluginSyncItem).count() == 4
        for i, cfg in enumerate(saved):
            key = cfg["source_key"]
            assert db.get(PluginSyncPR, (key, 42)).status == ("superseded" if i == 0 else "processed")
            assert db.get(PluginSyncSource, key).cursor == heads[cfg["repo_url"]]
            assert db.get(PluginSyncBinding, (key, "custom/group/one/deep/package"))
    calls = storage.upload_bytes.call_count
    assert client.post("/admin/plugin-sync").status_code == 422
    assert all(row["status"] == "success" for row in worker.get_status()["repositories"])
    assert client.post("/admin/plugin-sync", params={"source_key": saved[1]["source_key"]}).status_code == 202
    worker.tick()
    assert storage.upload_bytes.call_count == calls
    updated = {**saved[1], "head": heads[saved[1]["repo_url"]], "webhook_secret": ""}
    assert client.put("/admin/plugin-sync/sources", json=updated).status_code == 200
    assert _notify(client, "team/second", 82, "fixture-1", 43).status_code == 401


def test_discovery_permissions_and_validation(setup, monkeypatch):
    client = _admin_client()
    clone = Mock(side_effect=AssertionError("must reject before Git"))
    monkeypatch.setattr(worker, "_git_clone_at_ref", clone)
    body = {"repo_url": "https://gitcode.com/org/repo", "directories": ["plugins"], "head": "a" * 40}
    for branch in ("-v", "foo:bar", "*", "a..b", "refs/tags/latest", "foo/.git", "x y", "x\\z", "f" * 40):
        payload = {"repo_url": body["repo_url"], "branch": branch}
        assert client.post("/admin/plugin-sync/discover", json=payload).status_code == 422
    for path in ("", "../plugins", "C:/foo", "/abs", "foo//sub", ".git", ":(glob)**", "a\\b"):
        assert client.put("/admin/plugin-sync/sources", json={**body, "directories": [path]}).status_code == 422
    for bad in ("https://gitcode.com/../repo", "file:///tmp/example", "https://gitcode.com.evil.com/a/b"):
        assert client.post("/admin/plugin-sync/discover", json={"repo_url": bad}).status_code == 422
    client.app.dependency_overrides[require_auth] = _user_auth
    assert client.post("/admin/plugin-sync/discover", json={"repo_url": body["repo_url"]}).status_code == 403
    assert client.put("/admin/plugin-sync/sources", json=body).status_code == 403
    clone.assert_not_called()


def test_manifest_boundary_for_changes(tmp_path):
    (tmp_path / "a/b").mkdir(parents=True)
    (tmp_path / "a/b/manifest.json").touch()
    paths = ["a/b/code/deep/file.py", "a/b/code/foo.py", "a/readme.md"]
    assert entries.changed_roots(tmp_path, paths) == ["a/b"]
    (tmp_path / "manifest.json").touch()
    assert entries.changed_roots(tmp_path, paths) == [".", "a/b"]
    assert entries.changed_roots(tmp_path, paths, ("a",)) == ["a/b"]
    assert entries.changed_roots(tmp_path, paths, ("a/b/code",)) == []
    assert entries.changed_roots(tmp_path, ["removed/p/manifest.json", "removed/p/tool.py"]) == ["removed/p"]
    assert entries.changed_roots(tmp_path, ["src/file.py"]) == ["."]


def test_nested_packages_are_separate_distributions(tmp_path):
    _write(tmp_path)
    outer = tmp_path / "extensions/demo/package"
    _write(outer, system_name="nested")
    dest = tmp_path / "staging"
    _stage_package(outer, dest)
    assert (dest / "manifest.json").is_file() and (dest / "tool.py").is_file()
    assert not (dest / "plugins/demo").exists()
    assert not (dest / "extensions/nested/package").exists()


def test_admin_sources_keep_unique_repositories_and_project_ids(setup, monkeypatch):
    source = _register_source()
    client = _admin_client()
    scan = {"head": "b" * 40, "roots": ["tools/demo"], "project_id": ""}
    monkeypatch.setattr(worker, "discover", Mock(return_value=scan))
    body = {"repo_url": "https://gitcode.com/team/another", "project_id": "777",
            "directories": ["tools"], "head": scan["head"]}
    for conflict in ({"project_id": source.project_id}, {"repo_url": "https://gitcode.com/openjiuwen/agent-plugin/"}):
        assert client.put("/admin/plugin-sync/sources", json={**body, **conflict}).status_code == 409
    assert client.put("/admin/plugin-sync/sources", json=body).status_code == 200
    worker.initialize()
    first, second = worker.get_status()["repositories"]
    assert first["webhook_configured"] and not second["webhook_configured"]
    assert first["initial_sha"] == source.initial_sha and second["initial_sha"] == scan["head"]
    assert "fixture" not in json.dumps([first, second])


def test_auto_discovery_follows_manifest_moves_and_new_directories(setup, monkeypatch, local_plugin_repo):
    sessions, storage = setup
    repo, git, merge = local_plugin_repo

    def run(trigger="webhook"):
        worker.enqueue(trigger, source_key=key)
        worker.tick()
        return _status()["report"]["counts"]

    _write(repo)
    (repo / "extensions").rename(repo / "arbitrary")
    (repo / "plugins").rename(repo / "tools")
    template = repo / "templates" / "demo"
    template.mkdir(parents=True)
    (template / "manifest.json").write_text('{"package_type":"plugin","id":"{{PLUGIN_ID}}"}', encoding="utf-8")
    git("add", ".")
    git("commit", "-m", "initial plugins")
    client = _admin_client()
    body = {"repo_url": "https://gitcode.com/org/test.git"}
    scan = client.post("/admin/plugin-sync/discover", json=body).json()
    assert scan["roots"] == ["arbitrary/demo/package", "tools/demo"]
    result = client.put("/admin/plugin-sync/sources", json={**body, "head": scan["head"]})
    assert result.status_code == 200, result.text
    key = result.json()["source_key"]
    assert worker.sources()[0].automatic
    assert run("manual") == {"submitted": 2}
    full_scan = Mock(side_effect=AssertionError("unexpected full scan"))
    monkeypatch.setattr(worker, "_manifest_roots", full_scan)
    with sessions() as db:
        asset_id = db.query(PluginSyncBinding).filter_by(source_path="arbitrary/demo/package").one().asset_id
    uploads = storage.upload_bytes.call_count

    git("checkout", "-b", "topic2")
    moved = repo / "products/group/releases/v2"
    moved.parent.mkdir(parents=True)
    (repo / "arbitrary/demo/package").rename(moved)
    merge(2)
    assert run() == {"same_version": 1}
    assert storage.upload_bytes.call_count == uploads
    with sessions() as db:
        binding = db.query(PluginSyncBinding).filter_by(asset_id=asset_id).one()
        assert (binding.asset_id, binding.source_path) == (asset_id, "products/group/releases/v2")

    git("checkout", "-b", "topic3")
    manifest = moved / "manifest.json"
    content = json.loads(manifest.read_text(encoding="utf-8"))
    content["package"]["version"] = "1.0.1"
    manifest.write_text(json.dumps(content), encoding="utf-8")
    _write(repo / "previously-unknown", system_name="other", agent_name="another")
    merge(3)
    assert run() == {"submitted": 3}
    last_good = git("rev-parse", "HEAD")
    with sessions() as db:
        assert db.query(MarketAssetVersionDB).filter_by(asset_id=asset_id).count() == 2
        assert db.query(PluginSyncBinding).count() == 4
    git("checkout", "-b", "topic4")
    shutil.copytree(moved, repo / "copy")
    merge(4)
    assert run() == {"duplicate_identity": 1}
    assert _status()["report"]["issues"] == [{
        "path": "copy", "reason": "duplicate_identity", "plugin_id": "webui.demo",
        "bound_source": "org/test/products/group/releases/v2",
    }]
    with sessions() as db:
        binding = db.query(PluginSyncBinding).filter_by(asset_id=asset_id).one()
        assert binding.source_path == "products/group/releases/v2"

    git("checkout", "-b", "topic5")
    other = repo / "previously-unknown/extensions/other/package"
    (other / "tool.py").unlink()
    (other / "src").mkdir()
    (other / "src/read me.txt").write_text("new file", encoding="utf-8")
    (repo / "README.md").write_text("outside any plugin", encoding="utf-8")
    merge(5)
    inspect = Mock(wraps=worker.inspect_entry)
    monkeypatch.setattr(worker, "inspect_entry", inspect)
    assert run() == {"duplicate_identity": 1, "same_version": 1}
    assert [call.args[1] for call in inspect.call_args_list] == ["copy", "previously-unknown/extensions/other/package"]

    git("checkout", "-b", "topic6")
    (other / "manifest.json").unlink()
    merge(6)
    assert run() == {"duplicate_identity": 1, "deleted": 1}
    assert _status()["cursor"] == last_good
    with sessions() as db:
        assert db.query(PluginSyncBinding).count() == 4
    full_scan.assert_not_called()

    # A corrected snapshot clears the old conflict and can follow a unique moved plugin.
    monkeypatch.setattr(worker, "_manifest_roots", _manifest_roots)
    git("checkout", "-b", "topic7")
    git("rm", "-r", "copy")
    moved.rename(repo / "renamed")
    merge(7)
    run("manual")
    result = _status()
    assert result["report"]["counts"] == {"same_version": 3} and result["cursor"] == git("rev-parse", "HEAD")
    with sessions() as db:
        assert db.query(PluginSyncBinding).filter_by(asset_id=asset_id).one().source_path == "renamed"


@pytest.fixture
def sync_repo(setup, local_plugin_repo):
    """Run the real worker with Git history, a private DB and a readable object store."""
    sessions, storage = setup
    repo, git, merge = local_plugin_repo
    git("commit", "--allow-empty", "-m", "baseline")
    source = _register_source(git("rev-parse", "HEAD"), directories=(".",))
    objects = {}

    def upload(data, key, **kwargs):
        objects[key] = data
        return {"success": True}

    def sync(iid=None, head=None):
        worker.enqueue("webhook" if iid is not None else "manual", source_key=source.key, iid=iid, head=head)
        worker.tick()
        return _status()

    def delete(key):
        return objects.pop(key, None)

    def head(key):
        return {"success": key in objects, "exists": key in objects, "not_found": key not in objects}

    storage.upload_bytes.side_effect = upload
    storage.delete_object.side_effect = delete
    storage.head_object.side_effect = head
    storage.read_bytes.side_effect = objects.get
    return source, sync, objects


def test_overlapping_repositories_skip_conflicts_only_on_automatic_sync(setup, sync_repo, local_plugin_repo):
    sessions, _ = setup
    source, sync, _ = sync_repo
    repo, git, merge = local_plugin_repo
    git("checkout", "-b", "topic1")
    _write(repo)
    merge(1)
    assert sync(1)["report"]["counts"] == {"submitted": 2}
    baseline = git("rev-parse", "HEAD")
    fork = worker.save_source(worker.SaveSource(repo_url="https://gitcode.com/team/fork.git", head=baseline))

    def run(trigger, iid=None):
        assert worker.enqueue(trigger, source_key=fork, iid=iid)
        worker.tick()
        return next(s for s in worker.get_status()["repositories"] if s["source_key"] == fork)

    git("checkout", "-b", "topic2")
    _write(repo, "1.0.1")
    merge(2)
    auto = run("webhook", 2)
    assert auto["status"] == "success" and auto["cursor"] == git("rev-parse", "HEAD")
    assert auto["report"]["counts"] == {"unbound_asset_skipped": 2}
    assert {"path": "plugins/demo", "reason": "unbound_asset_skipped", "plugin_id": "demo",
            "bound_source": f"{source.repo}/plugins/demo"} in auto["report"]["issues"]
    assert worker.enqueue("webhook", source_key=fork, iid=2) is None

    git("checkout", "-b", "topic3")
    _write(repo, "1.0.2", agent_name="unique")
    merge(3)
    manual = run("manual")
    assert manual["status"] == "failed" and manual["cursor"] == auto["cursor"]
    assert manual["report"]["counts"] == {"submitted": 1, "unbound_asset": 2}
    daily = run("daily")
    assert daily["status"] == "success" and daily["cursor"] == git("rev-parse", "HEAD")
    assert daily["report"]["counts"] == {"same_version": 1, "unbound_asset_skipped": 2}
    assert run("manual")["report"]["counts"] == {"same_version": 1, "unbound_asset": 2}

    git("checkout", "-b", "topic4")
    _write(repo, "1.0.3", agent_name="unique")
    merge(4)
    later = run("webhook", 4)
    assert later["report"]["counts"] == {"submitted": 1, "unbound_asset_skipped": 1}
    assert later["cursor"] == git("rev-parse", "HEAD")
    with sessions() as db:
        assert db.get(PluginSyncPR, (fork, 2)).status == "processed"
        assert db.query(PluginSyncBinding).filter_by(source_key=fork).one().source_path == "plugins/unique"
        original = db.query(PluginSyncBinding).filter_by(source_key=source.key).all()
        assert len(original) == 2
        for binding in original:
            assert db.query(MarketAssetVersionDB).filter_by(asset_id=binding.asset_id).one().version == "1.0.0"


@pytest.mark.parametrize("trigger", ["webhook", "daily"])
def test_automatic_conflict_warnings_do_not_hide_other_failures(trigger):
    report = worker.Report(trigger)
    for i in range(21):
        report.record(f"plugins/{i}", "unbound_asset")
    assert len(report.issues) == 20 and report.retry_count == 0
    for reason in ("failed", "binding_conflict", "duplicate_identity"):
        report.record("plugins/other", reason)
    assert report.retry_count == 3


def test_bad_version_does_not_mask_read_failure(setup, sync_repo, local_plugin_repo, monkeypatch):
    sessions, _ = setup
    source, sync, objects = sync_repo
    repo, git, merge = local_plugin_repo
    base = git("rev-parse", "HEAD")
    git("checkout", "-b", "topic1")
    _write(repo)
    (repo / "plugins/demo/manifest.json").write_text('{"package_type":"plugin","id":"demo"}', encoding="utf-8")
    merge(1)
    read_bytes = type(repo).read_bytes

    def fail_system_read(path):
        if path.name == "manifest.json" and path.parent.name == "package":
            raise OSError("temporary read failure")
        return read_bytes(path)

    with monkeypatch.context() as patch:
        patch.setattr(type(repo), "read_bytes", fail_system_read)
        first = sync(1)
    assert first["status"] == "failed" and first["cursor"] == base and not objects
    assert first["report"]["counts"] == {"invalid_version": 1, "invalid_manifest_or_path": 1}
    with sessions() as db:
        assert db.get(PluginSyncPR, (source.key, 1)).status == "retry"

    git("checkout", "-b", "topic2")
    _write(repo)
    merge(2)
    fixed = sync(2)
    assert fixed["status"] == "success" and fixed["cursor"] == git("rev-parse", "HEAD")
    assert fixed["report"]["counts"] == {"submitted": 2}
    with sessions() as db:
        assert db.query(PluginSyncItem).filter_by(iid=1, status="invalid_version").count() == 1
        assert db.query(PluginSyncItem).filter_by(iid=1, status="submitted").count() == 1
        assert db.query(PluginSyncItem).filter_by(iid=2, status="submitted").count() == 1


@pytest.mark.parametrize("trigger", ["manual", "daily"])
def test_snapshot_advances_past_invalid_version(setup, sync_repo, local_plugin_repo, trigger):
    source, _, _ = sync_repo
    repo, git, merge = local_plugin_repo
    git("checkout", "-b", "topic1")
    _write(repo)
    (repo / "plugins/demo/manifest.json").write_text('{"package_type":"plugin","id":"demo"}', encoding="utf-8")
    merge(1)
    worker.enqueue(trigger, source_key=source.key)
    worker.tick()
    result = _status()
    assert result["cursor"] == git("rev-parse", "HEAD") and result["status"] == "success"
    assert result["report"]["counts"] == {"submitted": 1, "invalid_version": 1}


@pytest.mark.parametrize("upgrade,raises", [(False, False), (True, False), (True, True)])
def test_changelog_failure_retries_same_snapshot(setup, sync_repo, local_plugin_repo, upgrade, raises):
    sessions, storage = setup
    _, sync, objects = sync_repo
    repo, git, merge = local_plugin_repo
    if upgrade:
        git("checkout", "-b", "topic1")
        _write(repo)
        merge(1)
        sync()
    before = objects.copy()
    cursor = _status()["cursor"]
    git("checkout", "-b", "topic2")
    _write(repo, "1.0.1")
    merge(2)
    upload = storage.upload_bytes.side_effect

    def fail_changelog(data, key, **kwargs):
        if key.startswith("agent-plugins/") and key.endswith("/changelog.log"):
            if raises:
                raise TimeoutError("injected")
            return {"success": False, "error": "injected"}
        return upload(data, key, **kwargs)

    storage.upload_bytes.side_effect = fail_changelog
    failed = sync()
    assert failed["status"] == "failed" and failed["cursor"] == cursor
    assert failed["report"]["counts"] == {"failed": 1, "submitted": 1}
    with sessions() as db:
        # Main-site publish commits the new version before uploading its changelog.
        assert db.query(MarketAssetVersionDB).count() == (4 if upgrade else 2)
        assert db.query(MarketAssetDB).count() == 2
        assert db.query(PluginSyncBinding).count() == (2 if upgrade else 1)
        assert db.query(PluginSyncItem).filter_by(status="failed").count() == 1
    package = next(k for k in objects if k.startswith("agent-plugins/") and "/1.0.1/" in k and k.endswith(".zip"))
    log = PurePosixPath(package).with_name("changelog.log").as_posix()
    assert log not in objects
    storage.upload_bytes.side_effect = upload
    storage.upload_bytes.reset_mock()
    recovered = sync()
    assert recovered["cursor"] == git("rev-parse", "HEAD")
    assert recovered["report"]["counts"] == {"same_version": 2}
    storage.upload_bytes.assert_called_once()
    assert storage.upload_bytes.call_args.args[1] == log
    assert before.items() <= objects.items()
    with sessions() as db:
        assert db.query(PluginSyncBinding).count() == db.query(MarketAssetDB).count() == 2
        assert db.query(MarketAssetVersionDB).count() == (4 if upgrade else 2)
        for row in db.query(MarketAssetVersionDB):
            assert row.version.encode() in objects[row.file_path + "changelog.log"]
            assert row.publish_result == "pending_moderation"
    calls = storage.upload_bytes.call_count
    assert sync()["report"]["counts"] == {"same_version": 2}
    assert storage.upload_bytes.call_count == calls


@pytest.mark.parametrize("receipt", ["failed", "same_version", "unbound_asset"])
def test_legacy_changelog_needs_verified_binding(setup, sync_repo, local_plugin_repo, monkeypatch, receipt):
    sessions, storage = setup
    source, sync, objects = sync_repo
    repo, git, merge = local_plugin_repo
    git("checkout", "-b", "topic1")
    _write(repo)
    merge(1)
    sync()
    path = "plugins/demo"
    with sessions() as db:
        item = db.query(PluginSyncItem).filter_by(source_path=path).one()
        item.status = receipt
        asset_id = item.asset_id
        row = db.query(MarketAssetVersionDB).filter_by(asset_id=asset_id).one()
        row.changelog = f"GitCode snapshot @ {item.merge_sha[:12]}"
        key = row.file_path + "changelog.log"
        objects[key] = objects[key].split(b" [sync:")[0] + b"\n"
        if receipt == "unbound_asset":
            # Even a failed import is insufficient proof without the path-specific marker.
            item.status = "failed"
            item.asset_id = None
            db.delete(db.get(PluginSyncBinding, (source.key, path)))
        db.commit()
    original = objects.copy()
    del objects[key]
    storage.upload_bytes.reset_mock()
    if receipt == "unbound_asset":
        assert sync()["report"]["counts"]["unbound_asset"] == 1
        with sessions() as db:
            assert not db.get(PluginSyncBinding, (source.key, path))
            # An administrator independently verified the exact asset and restored the binding.
            db.add(PluginSyncBinding(source_key=source.key, source_path=path, asset_id=asset_id))
            db.commit()
    with monkeypatch.context() as patch:
        patch.setattr(storage.head_object, "side_effect", lambda key: {"success": False, "exists": None})
        assert sync()["status"] == "failed"
    with monkeypatch.context() as patch:
        patch.setattr(storage.read_bytes, "side_effect", lambda key: b"wrong zip")
        assert sync()["status"] == "failed"
    storage.upload_bytes.assert_not_called()
    upload = storage.upload_bytes.side_effect
    storage.upload_bytes.side_effect = Mock(return_value={"success": False})
    assert sync()["status"] == "failed"
    storage.upload_bytes.side_effect = upload
    storage.upload_bytes.reset_mock()
    assert sync()["status"] == "success"
    assert objects == original
    assert sync()["status"] == "success"
    storage.upload_bytes.assert_called_once()
    assert storage.upload_bytes.call_args.args[1] == key


def test_snapshot_deletions_in_scope_and_restoration(setup, sync_repo, local_plugin_repo):
    sessions, storage = setup
    source, sync, objects = sync_repo
    repo, git, merge = local_plugin_repo
    git("checkout", "-b", "topic1")
    _write(repo)
    merge(1)
    assert sync()["cursor"] == git("rev-parse", "HEAD")
    saved = objects.copy()
    git("checkout", "-b", "topic2")
    shutil.rmtree(repo / "plugins/demo")
    merge(2)
    scoped = source.model_copy(update={"directories": ("extensions",)})
    report = worker.Report()
    _run_snapshot(report, lambda: None, scoped)
    assert report.counts == {"same_version": 1}
    with sessions() as db:
        assert db.query(PluginSyncItem).filter_by(status="deleted").count() == 0
    assert sync()["report"]["counts"] == {"deleted": 1, "same_version": 1}
    assert sync()["report"]["counts"] == {"same_version": 1}
    git("checkout", "-b", "topic3")
    shutil.rmtree(repo / "extensions")
    merge(3)
    assert sync()["report"]["counts"] == {"deleted": 1}
    assert sync()["report"]["counts"] == {"no_changes": 1}
    git("checkout", "-b", "topic4")
    _write(repo)
    merge(4)
    assert sync()["report"]["counts"] == {"same_version": 2}
    git("checkout", "-b", "topic5")
    (repo / "plugins/demo/manifest.json").unlink()
    (repo / "extensions").rename(repo / "moved")
    merge(5)
    assert sync()["report"]["counts"] == {"deleted": 1, "same_version": 1}
    with sessions() as db:
        assert db.query(PluginSyncItem).filter_by(status="deleted").count() == 3
        assert db.query(PluginSyncBinding).count() == db.query(MarketAssetVersionDB).count() == 2
        assert db.get(PluginSyncBinding, (source.key, "moved/demo/package"))
    assert objects == saved


def test_non_plugin_manifest_at_bound_path_is_conflict(setup, sync_repo, local_plugin_repo):
    sessions, _ = setup
    _, sync, objects = sync_repo
    repo, git, merge = local_plugin_repo
    git("checkout", "-b", "topic1")
    _write(repo)
    merge(1)
    base = sync()["cursor"]
    saved = objects.copy()
    git("checkout", "-b", "topic2")
    for path in ("plugins/demo", "extensions/demo/package", "other"):
        (repo / path).mkdir(exist_ok=True)
        (repo / path / "manifest.json").write_text('{"package_type":"mcp","id":"demo"}', encoding="utf-8")
    merge(2)
    for result in (sync(2), sync()):
        assert result["status"] == "failed" and result["cursor"] == base
        assert result["report"]["counts"] == {"binding_conflict": 2}
    assert saved == objects
    with sessions() as db:
        assert db.query(PluginSyncBinding).count() == db.query(MarketAssetVersionDB).count() == 2
        assert db.query(PluginSyncItem).filter_by(status="binding_conflict").count() == 2


@pytest.mark.parametrize("during", [False, True])
def test_late_covered_merges_are_verified_not_reimported(
        setup, sync_repo, local_plugin_repo, local_clone, monkeypatch, during):
    sessions, storage = setup
    source, sync, _ = sync_repo
    repo, git, merge = local_plugin_repo
    tips, merges = {}, {}
    for iid in (1, 2):
        git("checkout", "-b", f"topic{iid}")
        _write(repo, f"1.0.{iid}")
        merge(iid)
        tips[iid] = git("rev-parse", "HEAD^2")
        merges[iid] = git("rev-parse", "HEAD")

    def deliver():
        for iid in (1, 2):
            worker.enqueue("webhook", source_key=source.key, iid=iid, head=tips[iid])

    def clone_with_notices(**kwargs):
        head = local_clone(**kwargs)
        deliver()
        return head

    with monkeypatch.context() as patch:
        if during:
            patch.setattr(worker, "_git_clone_at_ref", clone_with_notices)
        assert sync()["cursor"] == merges[2]
    if not during:
        deliver()
    storage.upload_bytes.reset_mock()
    worker.tick()
    result = _status()
    assert result["status"] == "success" and result["cursor"] == merges[2]
    assert result["report"]["counts"] == {"no_changes": 1}
    with sessions() as db:
        for iid in (1, 2):
            pr = db.get(PluginSyncPR, (source.key, iid))
            assert pr.status == "superseded" and pr.merge_sha == merges[iid]
    assert worker.enqueue("webhook", source_key=source.key, iid=2, head=tips[2]) is None
    storage.upload_bytes.assert_not_called()
    git("checkout", "-b", "topic3")
    _write(repo, "1.0.3")
    merge(3)
    assert sync(3, git("rev-parse", "HEAD^2"))["report"]["counts"] == {"submitted": 2}


def test_covered_notice_must_match_merge_and_unseen_stays_waiting(setup, sync_repo, local_plugin_repo):
    sessions, _ = setup
    source, sync, _ = sync_repo
    repo, git, merge = local_plugin_repo
    git("checkout", "-b", "topic1")
    _write(repo)
    merge(1)
    cursor = sync()["cursor"]
    worker.enqueue("webhook", source_key=source.key, iid=1, head="f" * 40)
    result = sync(2)
    assert result["cursor"] == cursor
    assert result["report"]["counts"] == {"merge_mismatch": 1, "pending_merge": 1}
    with sessions() as db:
        assert db.get(PluginSyncPR, (source.key, 1)).status == "waiting"
        assert db.get(PluginSyncPR, (source.key, 2)).status == "waiting"
    git("checkout", "-b", "topic2")
    _write(repo, "1.0.1")
    merge(2)
    worker.enqueue("webhook", source_key=source.key)
    worker.tick()
    assert _status()["report"]["counts"] == {"submitted": 2}



@pytest.mark.parametrize("failure", ["binding_commit", "lease"])
def test_interrupted_create_recovers_only_verified_package(setup, sync_repo, local_plugin_repo, monkeypatch, failure):
    from sqlalchemy import event
    from sqlalchemy.exc import SQLAlchemyError

    sessions, storage = setup
    source, sync, objects = sync_repo
    repo, git, merge = local_plugin_repo
    git("checkout", "-b", "topic1")
    _write(repo)
    shutil.rmtree(repo / "extensions")
    merge(1)

    def interrupt(db):
        if any(isinstance(row, PluginSyncBinding) for row in db.new):
            if failure == "lease":
                raise worker.LeaseLost("lease expired")
            raise SQLAlchemyError("binding failed")

    event.listen(sessions, "before_commit", interrupt)
    try:
        assert sync(1)["status"] == "failed"
    finally:
        event.remove(sessions, "before_commit", interrupt)
    with sessions() as db:
        assert db.query(PluginSyncBinding).count() == 0
        row = db.query(MarketAssetVersionDB).one()
        assert row.publish_result == "pending_moderation" and "[sync:" in row.changelog
        asset_id = row.asset_id
    storage.upload_bytes.reset_mock()
    with monkeypatch.context() as patch:
        patch.setattr(storage.read_bytes, "side_effect", lambda key: b"wrong package")
        assert sync()["status"] == "failed"
    with sessions() as db:
        assert db.query(PluginSyncBinding).count() == 0
    assert sync()["report"]["counts"] == {"same_version": 1}
    storage.upload_bytes.assert_not_called()
    git("checkout", "-b", "topic2")
    _write(repo, "1.0.1")
    shutil.rmtree(repo / "extensions")
    merge(2)
    assert sync(2)["report"]["counts"] == {"submitted": 1}
    with sessions() as db:
        assert db.query(PluginSyncBinding).one().asset_id == asset_id
        assert db.query(MarketAssetVersionDB).filter_by(asset_id=asset_id).count() == 2


def test_unconfirmed_move_reports_original_source_and_preserves_receipt(setup, tmp_path):
    sessions, storage = setup
    source = _register_source()
    _write(tmp_path)
    path = "plugins/demo"
    previous = "plugins/previous"
    with sessions() as db:
        db.add(MarketAssetDB(asset_id="original", publisher_id="official", asset_type="agent-plugin",
                             name="demo", display_name="Demo", publisher_name="Official"))
        db.add(PluginSyncBinding(source_key=source.key, source_path=previous, asset_id="original"))
        db.commit()
    report = worker.Report("webhook")
    _apply(tmp_path, source, 1, "a" * 40, [path], report, lambda: None)
    assert report.issues == [{"path": path, "reason": "unbound_asset_skipped", "plugin_id": "demo",
                              "bound_source": f"{source.repo}/{previous}"}]
    assert report.retry_count == 0
    with sessions() as db:
        assert db.query(PluginSyncItem).one().status == "unbound_asset"
        assert db.query(PluginSyncBinding).one().source_path == previous
    storage.upload_bytes.assert_not_called()


def test_repaired_move_uses_same_asset_only_after_confirmed_deletion(setup, sync_repo, local_plugin_repo, monkeypatch):
    sessions, _ = setup
    source, sync, _ = sync_repo
    repo, git, merge = local_plugin_repo
    git("checkout", "-b", "topic1")
    _write(repo)
    merge(1)
    assert sync(1)["report"]["counts"] == {"submitted": 2}
    with sessions() as db:
        original = db.get(PluginSyncBinding, (source.key, "plugins/demo")).asset_id
    full_scan = Mock(side_effect=AssertionError("unexpected full scan"))
    monkeypatch.setattr(worker, "_manifest_roots", full_scan)
    git("checkout", "-b", "topic2")
    _write(repo, "1.0")
    (repo / "plugins").rename(repo / "tools")
    merge(2)
    assert sync(2)["report"]["counts"] == {"invalid_version": 2, "deleted": 1}
    git("checkout", "-b", "topic3")
    manifest = repo / "tools/demo/manifest.json"
    manifest.write_text(json.dumps({**json.loads(manifest.read_text(encoding="utf-8")), "version": "1.0.1"}),
                        encoding="utf-8")
    merge(3)
    with sessions() as db:
        # Even a matching deletion receipt cannot authorize a move from outside the selection.
        entry = entries.inspect_entry(repo, "tools/demo")
        action, _, _ = entries.plan_entry(db, source.key, entry, repo=repo, directories=("tools",))
        assert action == "unbound_asset"
        db.get(PluginSyncSource, source.key).directories = ["plugins", "tools"]
        db.commit()
    assert sync(3)["report"]["counts"] == {"submitted": 1}
    with sessions() as db:
        assert db.get(PluginSyncBinding, (source.key, "plugins/demo")) is None
        assert db.get(PluginSyncBinding, (source.key, "tools/demo")).asset_id == original
        assert db.query(MarketAssetVersionDB).filter_by(asset_id=original).count() == 2


def test_keep_existing_scope_during_bad_manifest(setup, sync_repo, local_plugin_repo):
    source, sync, _ = sync_repo
    repo, git, merge = local_plugin_repo
    git("checkout", "-b", "topic1")
    _write(repo)
    merge(1)

    def save(*directories):
        worker.save_source(worker.SaveSource(source_key=source.key, repo_url=source.repo_url,
                                             head=git("rev-parse", "HEAD"), directories=directories))

    save("plugins", "extensions")
    assert sync()["report"]["counts"] == {"submitted": 2}
    git("checkout", "-b", "topic2")
    manifest = repo / "plugins/demo/manifest.json"
    content = json.loads(manifest.read_text(encoding="utf-8"))
    manifest.write_text(json.dumps({**content, "version": "1.0"}), encoding="utf-8")
    merge(2)
    assert sync(2)["report"]["counts"] == {"invalid_version": 1}
    assert worker.discover(source.repo_url)["roots"] == ["extensions/demo/package"]
    save("plugins", "extensions")
    assert worker.sources()[0].directories == ("extensions", "plugins")
    with pytest.raises(ValueError, match="Select a directory"):
        save("extensions", "plugins", "missing")
    git("checkout", "-b", "topic3")
    manifest.write_text(json.dumps({**content, "version": "1.0.1"}), encoding="utf-8")
    merge(3)
    assert sync(3)["report"]["counts"] == {"submitted": 1}
    save("extensions")
    assert worker.sources()[0].directories == ("extensions",)
