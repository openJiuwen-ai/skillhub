# Copyright (c) Huawei Technologies Co., Ltd. 2026. All rights reserved.

"""Publish must reject over-quota skills before upload and roll back leftover objects."""

from __future__ import annotations

import hashlib
import io
import os
import zipfile
from types import SimpleNamespace

import pytest
import yaml
from sqlalchemy import create_engine
from sqlalchemy.exc import OperationalError
from sqlalchemy.orm import sessionmaker

os.environ.setdefault("STORE_DB_URL", "mysql+pymysql://test:test@127.0.0.1:3306/test")

from plugins_market.core.errors import PublishError
from plugins_market.models.base import Base
from plugins_market.services import plugin


class _MemoryStorage:
    def __init__(self):
        self.objects = {}
        self.deleted = []
        self.fail_suffix = None
        self.delete_error = False
        self.delete_raise = False

    def upload_bytes(self, content, key, metadata=None):
        if self.fail_suffix and key.endswith(self.fail_suffix):
            return {"success": False, "error": f"forced failure for {key}"}
        self.objects[key] = (bytes(content), dict(metadata or {}))
        return {"success": True, "key": key}

    def delete_object(self, key):
        self.deleted.append(key)
        if self.delete_raise:
            raise RuntimeError("forced delete boom")
        if self.delete_error:
            return {"success": False, "error": "forced delete failed", "key": key}
        self.objects.pop(key, None)
        return {"success": True, "key": key}

    def list_keys(self, prefix=""):
        return [key for key in self.objects if key.startswith(prefix)]


@pytest.fixture
def hub(monkeypatch):
    for function in (
        "audit_log",
        "notify_review_admins_new_skill_submission",
        "notify_publisher_skill_manual_review_approved",
        "notify_publisher_skill_manual_review_rejected",
    ):
        monkeypatch.setattr(plugin, function, lambda *args, **kwargs: None)
    monkeypatch.setattr(plugin.settings, "skill_review_enabled", False)
    monkeypatch.setattr(plugin.settings, "system_admin_user", "system-test")
    monkeypatch.setattr(plugin.settings, "max_skills_per_user", 1)
    engine = create_engine("sqlite:///:memory:")
    Base.metadata.create_all(engine)
    db = sessionmaker(bind=engine, autoflush=False)()
    try:
        yield SimpleNamespace(db=db, storage=_MemoryStorage())
    finally:
        db.close()
        engine.dispose()


def _zip(name, *, version="1.0.0", body="# Skill\n"):
    front = {"name": name, "description": "Quota regression skill"}
    manifest = {
        "name": name,
        "version": version,
        "display_name": name,
        "description": "Quota regression skill",
        "runtime": {"type": "skill"},
        "metadata": {"author": "creator", "tags": []},
    }
    stream = io.BytesIO()
    with zipfile.ZipFile(stream, "w", zipfile.ZIP_DEFLATED) as archive:
        archive.writestr(f"{name}/plugin.yaml", yaml.safe_dump(manifest))
        archive.writestr(
            f"{name}/{name}/SKILL.md",
            "---\n" + yaml.safe_dump(front, sort_keys=False) + "---\n" + body,
        )
    return stream.getvalue()


def _publish(
    hub,
    content,
    *,
    user="creator",
    plugin_version=None,
    force=False,
    plugin_id=None,
    **overrides,
):
    return plugin.publish(
        user_id=user,
        content=content,
        filename="package.zip",
        expected_checksum=hashlib.sha256(content).hexdigest(),
        plugin_id=plugin_id,
        plugin_version=plugin_version,
        version_desc=None,
        force=force,
        db=hub.db,
        storage=hub.storage,
        **overrides,
    )


def test_quota_exceeded_does_not_upload_objects(hub):
    first = _publish(hub, _zip("skill-one"))
    assert first.plugin_id
    keys_after_first = set(hub.storage.list_keys())
    assert keys_after_first

    with pytest.raises(PublishError) as exc:
        _publish(hub, _zip("skill-two"))
    assert exc.value.error == "skill_limit_exceeded"
    assert exc.value.code == 409
    assert set(hub.storage.list_keys()) == keys_after_first
    assert hub.storage.deleted == []


def test_already_at_quota_uploads_nothing(hub, monkeypatch):
    monkeypatch.setattr(
        plugin.MarketAssetRepository,
        "count_skills_by_publisher",
        lambda self, user_id: 1,
    )
    with pytest.raises(PublishError) as exc:
        _publish(hub, _zip("skill-blocked"))
    assert exc.value.error == "skill_limit_exceeded"
    assert hub.storage.objects == {}
    assert hub.storage.deleted == []


def test_failed_readme_upload_rolls_back_prior_objects(hub):
    hub.storage.fail_suffix = "readme.md"
    with pytest.raises(PublishError) as exc:
        _publish(hub, _zip("skill-readme-fail"))
    assert exc.value.error == "storage_error"
    assert hub.storage.objects == {}
    assert any(key.endswith(".zip") for key in hub.storage.deleted)


def test_delete_failure_does_not_mask_storage_error(hub):
    hub.storage.fail_suffix = "readme.md"
    hub.storage.delete_error = True
    with pytest.raises(PublishError) as exc:
        _publish(hub, _zip("skill-delete-error"))
    assert exc.value.error == "storage_error"
    # zip may remain if delete_object reports failure without popping
    assert exc.value.error != "forced delete failed"


def test_delete_exception_does_not_mask_storage_error(hub):
    hub.storage.fail_suffix = "readme.md"
    hub.storage.delete_raise = True
    with pytest.raises(PublishError) as exc:
        _publish(hub, _zip("skill-delete-raise"))
    assert exc.value.error == "storage_error"


def test_successful_publish_keeps_uploaded_objects(hub, monkeypatch):
    monkeypatch.setattr(plugin.settings, "max_skills_per_user", 0)
    result = _publish(hub, _zip("skill-ok"))
    assert result.plugin_id
    keys = hub.storage.list_keys()
    assert any(key.endswith(".zip") for key in keys)
    assert hub.storage.deleted == []


def test_failed_force_overwrite_does_not_delete_live_zip(hub, monkeypatch):
    """Force overwrite reuses the live version keys; a later upload failure must not delete them."""
    monkeypatch.setattr(plugin.settings, "max_skills_per_user", 0)
    _publish(hub, _zip("skill-force", body="# Original\n"))
    zip_keys = [key for key in hub.storage.list_keys() if key.endswith(".zip")]
    assert len(zip_keys) == 1
    live_zip = zip_keys[0]
    original = hub.storage.objects[live_zip][0]
    assert original

    hub.storage.fail_suffix = "readme.md"
    with pytest.raises(PublishError) as exc:
        _publish(hub, _zip("skill-force", body="# Overwrite\n"), force=True)
    assert exc.value.error == "storage_error"
    assert live_zip in hub.storage.objects
    # zip upload already replaced the live object; it must still be present
    assert live_zip not in hub.storage.deleted
    assert hub.storage.objects[live_zip][0] != b""


def test_unexpected_db_error_rolls_back_uploaded_objects(hub, monkeypatch):
    content = _zip("transient")

    def boom():
        raise OperationalError("commit", {}, Exception("connection lost"))

    monkeypatch.setattr(hub.db, "commit", boom)
    with pytest.raises(OperationalError):
        _publish(hub, content)
    assert hub.storage.objects == {}
    assert hub.storage.deleted


def test_failed_force_overwrite_after_rename_rolls_back_new_zip(hub, monkeypatch):
    """Renamed force overwrite writes a new zip key; failure must not leave that orphan."""
    monkeypatch.setattr(plugin.settings, "max_skills_per_user", 0)
    monkeypatch.setattr(plugin, "_validate_asset_name_immutable_for_skill", lambda *a, **k: None)
    first = _publish(hub, _zip("skill-old", body="# Original\n"))
    zip_keys = [key for key in hub.storage.list_keys() if key.endswith(".zip")]
    assert len(zip_keys) == 1
    live_zip = zip_keys[0]
    original = hub.storage.objects[live_zip][0]
    assert "skill-old" in live_zip

    hub.storage.fail_suffix = "readme.md"
    with pytest.raises(PublishError) as exc:
        _publish(
            hub,
            _zip("skill-new", body="# Overwrite\n"),
            force=True,
            plugin_id=first.plugin_id,
        )
    assert exc.value.error == "storage_error"
    assert live_zip in hub.storage.objects
    assert hub.storage.objects[live_zip][0] == original
    assert live_zip not in hub.storage.deleted
    new_zips = [key for key in hub.storage.deleted if key.endswith(".zip")]
    assert new_zips
    assert all("skill-new" in key for key in new_zips)
    assert all(key not in hub.storage.objects for key in new_zips)

