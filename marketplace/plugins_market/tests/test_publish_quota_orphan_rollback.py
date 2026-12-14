# Copyright (c) Huawei Technologies Co., Ltd. 2026. All rights reserved.

"""发布配额前移与上传失败回滚（#259）回归测试。

原顺序：先上传 zip/icon/preview/readme 四类对象，之后才校验发布配额——超限
拒绝时对象已落桶却无 DB 行引用，成为孤儿。回滚登记只收集「本次新写入、无
既有版本行引用」的 key；force 覆盖既有版本的 key 被既有版本行引用，不回滚。
"""

from __future__ import annotations

import hashlib
import io
import os
import zipfile
from types import SimpleNamespace

import pytest
import yaml
from sqlalchemy import create_engine
from sqlalchemy.orm import sessionmaker

os.environ.setdefault("STORE_DB_URL", "mysql+pymysql://test:test@127.0.0.1:3306/test")

from plugins_market.core.errors import PublishError
from plugins_market.models.base import Base
from plugins_market.services import plugin


class _MemoryStorage:
    """记录对象写入/删除，便于断言孤儿回滚。"""

    def __init__(self):
        self.objects = {}
        self.deleted_keys = []
        self.config = SimpleNamespace(bucket_name="quota-test")
        self.s3_client = self

    def upload_bytes(self, content, key, metadata=None):
        self.objects[key] = (bytes(content), dict(metadata or {}))
        return {"success": True, "key": key}

    def delete_object(self, key):
        self.deleted_keys.append(key)
        self.objects.pop(key, None)
        return {"success": True}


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
    monkeypatch.setattr(plugin.settings, "max_skills_per_user", 0)
    engine = create_engine("sqlite:///:memory:")
    Base.metadata.create_all(engine)
    db = sessionmaker(bind=engine, autoflush=False)()
    try:
        yield SimpleNamespace(db=db, storage=_MemoryStorage())
    finally:
        db.close()
        engine.dispose()


def _zip(name: str, *, version: str = "1.0.0") -> bytes:
    manifest = {
        "name": name,
        "version": version,
        "display_name": name,
        "description": "quota test skill",
        "runtime": {"type": "skill"},
        "metadata": {"author": "creator", "tags": []},
    }
    front = {"name": name, "description": "quota test skill"}
    stream = io.BytesIO()
    with zipfile.ZipFile(stream, "w", zipfile.ZIP_DEFLATED) as archive:
        archive.writestr(f"{name}/plugin.yaml", yaml.safe_dump(manifest))
        archive.writestr(
            f"{name}/{name}/SKILL.md",
            "---\n" + yaml.safe_dump(front, sort_keys=False) + "---\nbody\n",
        )
    return stream.getvalue()


def _publish(hub, content: bytes, *, user: str = "creator", **overrides):
    return plugin.publish(
        user_id=user,
        content=content,
        filename="package.zip",
        expected_checksum=hashlib.sha256(content).hexdigest(),
        plugin_id=None,
        plugin_version=None,
        version_desc=None,
        force=False,
        db=hub.db,
        storage=hub.storage,
        **overrides,
    )


def test_quota_exceeded_rejects_before_any_object_write(hub, monkeypatch):
    """超限拒绝发生在任何对象写入之前：桶内不产生孤儿对象。"""
    monkeypatch.setattr(plugin.settings, "max_skills_per_user", 1)
    _publish(hub, _zip("quota-first"))

    with pytest.raises(PublishError) as raised:
        _publish(hub, _zip("quota-second"))
    assert raised.value.error == "skill_limit_exceeded"

    # 第二个 skill 的 zip/readme 均未写入
    assert not any("quota-second" in key for key in hub.storage.objects)
    # 第一个 skill 的对象不受影响
    assert any("quota-first" in key for key in hub.storage.objects)


def test_idempotent_same_artifact_retry_still_passes_at_quota_limit(hub, monkeypatch):
    """配额前移不得破坏幂等重试：顶格用户重发同版本同内容仍走去重返回。"""
    monkeypatch.setattr(plugin.settings, "max_skills_per_user", 1)
    content = _zip("quota-dedup")
    first = _publish(hub, content)
    assert first.deduplicated is False

    retry = _publish(hub, content)
    assert retry.deduplicated is True


def test_readme_upload_failure_rolls_back_uploaded_objects(hub, monkeypatch):
    """icon/preview/readme 任一上传失败：已成功写入的 zip 回滚删除。"""
    content = _zip("rollback-skill")
    original = hub.storage.upload_bytes

    def failing_upload(content_arg, key, metadata=None):
        if key.endswith("readme.md"):
            return {"success": False, "error": "boom"}
        return original(content_arg, key, metadata=metadata)

    monkeypatch.setattr(hub.storage, "upload_bytes", failing_upload)

    with pytest.raises(PublishError) as raised:
        _publish(hub, content)
    assert raised.value.error == "storage_error"

    # zip 已上传又被回滚删除；readme 本就失败未写入 -> 桶内无该 skill 任何对象
    assert not any("rollback-skill" in key for key in hub.storage.objects)
    assert any(key.endswith(".zip") and "rollback-skill" in key for key in hub.storage.deleted_keys)


def test_rollback_delete_failure_does_not_mask_original_error(hub, monkeypatch):
    """回滚删除本身失败仅记 warning，不掩盖原始发布异常。"""
    content = _zip("rollback-mask")
    original = hub.storage.upload_bytes

    def failing_upload(content_arg, key, metadata=None):
        if key.endswith("readme.md"):
            return {"success": False, "error": "boom"}
        return original(content_arg, key, metadata=metadata)

    def failing_delete(key):
        raise RuntimeError("delete failed")

    monkeypatch.setattr(hub.storage, "upload_bytes", failing_upload)
    monkeypatch.setattr(hub.storage, "delete_object", failing_delete)

    with pytest.raises(PublishError) as raised:
        _publish(hub, content)
    # 原始异常是 README 上传失败（mock 注入的 error 文案），不是回滚删除的 RuntimeError
    assert raised.value.error == "storage_error"
    assert raised.value.message == "boom"
