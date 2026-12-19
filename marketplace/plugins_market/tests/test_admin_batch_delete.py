# Copyright (c) Huawei Technologies Co., Ltd. 2026. All rights reserved.

"""管理员批量删除资产（POST /plugins/batch-delete，仅系统管理员）回归测试。

- 鉴权：非系统管理员（普通用户/审核管理员）一律 403；
- 逐条容错：单条失败不中断、不回滚已删，summary+results 自描述；
- 级联：market_assets / versions / reviews / 组授权 全部删除，重试幂等；
- 索引挂点：资产整行删除后入队 removed（与 publish/approve 挂点同防护）。
"""

from __future__ import annotations

import os
from typing import Any, Dict, List, Optional

import pytest
from fastapi import FastAPI, HTTPException
from fastapi.testclient import TestClient
from sqlalchemy import create_engine
from sqlalchemy.orm import sessionmaker
from sqlalchemy.pool import StaticPool

os.environ.setdefault("STORE_DB_URL", "mysql+pymysql://test:test@127.0.0.1:3306/test")

from plugins_market.core.auth import AuthContext, require_auth
from plugins_market.core.database import get_db
from plugins_market.core.s3_storage_client import get_storage_client
from plugins_market.models.base import Base
from plugins_market.models.market_assets import (
    MarketAssetDB,
    MarketAssetVersionDB,
    MarketSkillReviewDB,
)
from plugins_market.repositories.market_assets_repository import (
    MarketAssetRepository,
    MarketAssetVersionRepository,
)
from plugins_market.routers.plugin import router as plugin_router
from plugins_market.services.plugin import admin_batch_delete_assets_service


# ────────────────────────── 测试基建 ──────────────────────────


def _db():
    # StaticPool + check_same_thread=False：TestClient 的同步 endpoint 在线程池
    # 执行，内存库须跨线程共享同一连接（否则各线程各见一个空库）。
    engine = create_engine(
        "sqlite:///:memory:",
        connect_args={"check_same_thread": False},
        poolclass=StaticPool,
    )
    Base.metadata.create_all(engine)
    return sessionmaker(bind=engine, autoflush=False)()


class _StorageStub:
    """OBS 桩：bucket=bkt；delete_prefix 恒成功并记录调用。"""

    config = type("C", (), {"bucket_name": "bkt", "storage_type": "OBS"})()

    def __init__(self) -> None:
        self.delete_prefix_calls: List[str] = []

    def delete_prefix(self, prefix: str) -> Dict[str, Any]:
        self.delete_prefix_calls.append(prefix)
        return {"success": True, "deleted": 1, "errors": []}


class _RedisCapture:
    """记录 enqueue 目标命令的桩。"""

    def __init__(self) -> None:
        self.sadd_calls: List[tuple] = []

    def sadd(self, key: str, *values: str) -> int:
        self.sadd_calls.append((key, values))
        return len(values)


def _sys_admin(user_id: str = "sys-admin") -> AuthContext:
    return AuthContext(is_admin=True, acting_user_id=user_id, acting_user_name=user_id)


def _normal_user(user_id: str = "user-1") -> AuthContext:
    return AuthContext(is_admin=False, acting_user_id=user_id, acting_user_name=user_id)


def _mod_admin(user_id: str = "mod-admin") -> AuthContext:
    return AuthContext(
        is_admin=False,
        acting_user_id=user_id,
        acting_user_name=user_id,
        is_market_moderation_admin=True,
    )


def _skill_asset(
    *,
    asset_id: str = "skill-1",
    publisher_id: str = "publisher-1",
    name: Optional[str] = None,
    public_latest_version: Optional[str] = "1.2.0",
    latest_version: str = "1.2.0",
) -> MarketAssetDB:
    # name 缺省按 asset_id 派生，避免同 publisher 下 UNIQUE(publisher, type, name) 冲突
    resolved_name = name or f"demo-{asset_id}"
    return MarketAssetDB(
        asset_id=asset_id,
        asset_type="plugin",
        name=resolved_name,
        display_name=resolved_name,
        publisher_id=publisher_id,
        publisher_name=publisher_id,
        status="PUBLISHED",
        plugin_type="skill",
        publish_result="publish_success",
        public_latest_version=public_latest_version,
        latest_version=latest_version,
        moderation_status="APPROVED",
        visibility="public",
        view_count=0,
        install_count=0,
        like_count=0,
        star_count=0,
        review_count=0,
        average_rating=8.0,
        create_time=1,
        update_time=1,
        short_desc="desc",
    )


def _version(*, asset_id: str, version: str = "1.2.0") -> MarketAssetVersionDB:
    return MarketAssetVersionDB(
        version_id=f"ver-{asset_id}-{version}",
        asset_id=asset_id,
        version=version,
        status="ACTIVE",
        create_time=1,
        file_path=f"path/{asset_id}/{version}/pkg.zip",
        moderation_status="APPROVED",
        publish_result="publish_success",
        has_icon=False,
    )


def _seed_skill(db, **kw) -> str:
    asset = _skill_asset(**kw)
    db.add(asset)
    db.add(_version(asset_id=asset.asset_id, version=asset.latest_version or "1.0.0"))
    db.commit()
    return asset.asset_id


def _index_patches(monkeypatch: pytest.MonkeyPatch, *, enabled: bool = True):
    """挂点入队补丁：捕获 enqueue 调用，Redis 桩，flush 开关。"""
    from plugins_market.services import plugin as plugin_service

    captured: List[tuple] = []

    def fake_enqueue(redis_client, group, added_paths=(), removed_paths=()):
        captured.append((group, tuple(added_paths), tuple(removed_paths)))

    monkeypatch.setattr(
        "plugins_market.retrieval.index_flush.enqueue_index_changes", fake_enqueue
    )

    def fake_redis_client() -> _RedisCapture:
        return _RedisCapture()

    monkeypatch.setattr(
        "plugins_market.core.redis_client.get_shared_redis_client", fake_redis_client
    )
    monkeypatch.setattr(plugin_service.settings, "retrieval_index_flush_enabled", enabled)
    return captured


# ────────────────────────── service 级 ──────────────────────────


@pytest.mark.parametrize("ctx_factory", [_normal_user, _mod_admin])
def test_batch_delete_requires_system_admin(ctx_factory) -> None:
    """非系统管理员（普通用户 / 审核管理员）一律 403。"""
    db = _db()
    with pytest.raises(HTTPException) as exc_info:
        admin_batch_delete_assets_service(
            auth=ctx_factory(),
            db=db,
            storage=_StorageStub(),
            asset_ids=["skill-1"],
        )
    assert exc_info.value.status_code == 403


def test_batch_delete_mixed_batch_reports_per_asset_results(
    monkeypatch: pytest.MonkeyPatch,
) -> None:
    """2 个存在 + 1 个不存在：200 语义，summary (3,2,1)，明细逐条自描述。"""
    db = _db()
    _index_patches(monkeypatch, enabled=False)
    aid1 = _seed_skill(db, asset_id="skill-1")
    aid2 = _seed_skill(db, asset_id="skill-2", publisher_id="publisher-2")

    data = admin_batch_delete_assets_service(
        auth=_sys_admin(),
        db=db,
        storage=_StorageStub(),
        asset_ids=[aid1, "missing-1", aid2],
    )

    assert data.summary.total == 3
    assert data.summary.ok == 2
    assert data.summary.failed == 1
    by_id = {item.asset_id: item for item in data.results}
    assert by_id[aid1].status == "deleted"
    assert by_id[aid1].name == "demo-skill-1"
    assert by_id["missing-1"].status == "error"
    assert by_id["missing-1"].error == "plugin_not_found"
    assert by_id["missing-1"].status_code == 404

    # 级联：资产行、版本行、审核记录全部删除
    asset_repo = MarketAssetRepository(db)
    version_repo = MarketAssetVersionRepository(db)
    for aid in (aid1, aid2):
        assert asset_repo.get_by_asset_id(aid) is None
        assert version_repo.list_versions(aid) == []
        assert db.query(MarketSkillReviewDB).filter_by(asset_id=aid).count() == 0


def test_batch_delete_dedup_preserves_order(monkeypatch: pytest.MonkeyPatch) -> None:
    """重复与空白 ID 去重保序；total 按去重后计。"""
    db = _db()
    _index_patches(monkeypatch, enabled=False)
    aid = _seed_skill(db, asset_id="skill-1")

    data = admin_batch_delete_assets_service(
        auth=_sys_admin(),
        db=db,
        storage=_StorageStub(),
        asset_ids=[aid, "  ", aid],
    )

    assert data.summary.total == 1
    assert data.summary.ok == 1
    assert [item.asset_id for item in data.results] == [aid]


def test_batch_delete_is_idempotent_on_retry(monkeypatch: pytest.MonkeyPatch) -> None:
    """重试幂等：已删除的资产再次删除报 not found 明细，不抛错。"""
    db = _db()
    _index_patches(monkeypatch, enabled=False)
    aid = _seed_skill(db, asset_id="skill-1")

    first = admin_batch_delete_assets_service(
        auth=_sys_admin(), db=db, storage=_StorageStub(), asset_ids=[aid]
    )
    assert first.summary.ok == 1

    second = admin_batch_delete_assets_service(
        auth=_sys_admin(), db=db, storage=_StorageStub(), asset_ids=[aid]
    )
    assert second.summary.ok == 0
    assert second.summary.failed == 1
    assert second.results[0].error == "plugin_not_found"


def test_batch_delete_continues_after_unexpected_error(
    monkeypatch: pytest.MonkeyPatch,
) -> None:
    """单条意外异常不中断批次：记 internal_error，后续资产正常删除。"""
    db = _db()
    _index_patches(monkeypatch, enabled=False)
    aid1 = _seed_skill(db, asset_id="skill-1")
    aid2 = _seed_skill(db, asset_id="skill-2")

    from plugins_market.services import plugin as plugin_service

    real_delete = plugin_service.delete_plugin_version_service
    calls: List[str] = []

    def flaky_delete(asset_id, version, auth, db, storage):
        calls.append(asset_id)
        if asset_id == aid1:
            raise RuntimeError("boom")
        return real_delete(
            asset_id=asset_id, version=version, auth=auth, db=db, storage=storage
        )

    monkeypatch.setattr(plugin_service, "delete_plugin_version_service", flaky_delete)

    data = admin_batch_delete_assets_service(
        auth=_sys_admin(), db=db, storage=_StorageStub(), asset_ids=[aid1, aid2]
    )

    assert data.summary.ok == 1
    assert data.summary.failed == 1
    failed = next(item for item in data.results if item.status == "error")
    assert failed.error == "internal_error"
    assert failed.status_code == 500
    assert calls == [aid1, aid2]


def test_batch_delete_rolls_back_pending_changes_on_http_exception(
    monkeypatch: pytest.MonkeyPatch,
) -> None:
    """HTTPException 分支回滚脏会话，保证逐条事务隔离（检视意见修复回归）。

    失败条目残留的 pending 变更不得随后续条目的 commit 一并提交。
    """
    db = _db()
    _index_patches(monkeypatch, enabled=False)
    aid1 = _seed_skill(db, asset_id="skill-1")
    aid2 = _seed_skill(db, asset_id="skill-2")

    from plugins_market.services import plugin as plugin_service

    real_delete = plugin_service.delete_plugin_version_service

    def dirty_delete(asset_id, version, auth, db, storage):
        if asset_id == aid1:
            # 模拟未来单删服务"部分写库后抛错且不自带回滚"的脆弱场景：
            # 先留下未提交的脏行，再抛 HTTPException
            db.add(_skill_asset(asset_id="rogue-row", publisher_id="rogue"))
            raise HTTPException(
                status_code=502,
                detail={"error": "storage_error", "message": "boom"},
            )
        return real_delete(
            asset_id=asset_id, version=version, auth=auth, db=db, storage=storage
        )

    monkeypatch.setattr(plugin_service, "delete_plugin_version_service", dirty_delete)

    data = admin_batch_delete_assets_service(
        auth=_sys_admin(), db=db, storage=_StorageStub(), asset_ids=[aid1, aid2]
    )

    assert data.summary.ok == 1
    assert data.summary.failed == 1
    failed = next(item for item in data.results if item.status == "error")
    assert failed.status_code == 502
    # 脏行已被回滚：skill-2 的 commit 没有把 rogue-row 一起带进去
    db.expire_all()
    assert MarketAssetRepository(db).get_by_asset_id("rogue-row") is None
    # skill-2 正常删除
    assert MarketAssetRepository(db).get_by_asset_id(aid2) is None


# ────────────────────────── 索引挂点 ──────────────────────────


def test_delete_enqueues_index_removal_for_public_skill(
    monkeypatch: pytest.MonkeyPatch,
) -> None:
    """删除公开 skill 资产 → 入队 removed（obs scheme，与全量索引同口径）。"""
    db = _db()
    captured = _index_patches(monkeypatch, enabled=True)
    aid = _seed_skill(db, asset_id="skill-1")

    admin_batch_delete_assets_service(
        auth=_sys_admin(), db=db, storage=_StorageStub(), asset_ids=[aid]
    )

    assert captured == [
        ("skill", (), ("obs://bkt/skills/publisher-1/skill-1/1.2.0/demo-skill-1_1.2.0.zip",))
    ]


def test_delete_skips_index_enqueue_without_public_version(
    monkeypatch: pytest.MonkeyPatch,
) -> None:
    """无公开/最新版本的资产不在公开索引：删除不入队。"""
    db = _db()
    captured = _index_patches(monkeypatch, enabled=True)
    asset = _skill_asset(asset_id="skill-1", public_latest_version=None, latest_version="")
    db.add(asset)
    db.add(_version(asset_id="skill-1", version="1.0.0"))
    db.commit()

    data = admin_batch_delete_assets_service(
        auth=_sys_admin(), db=db, storage=_StorageStub(), asset_ids=["skill-1"]
    )

    assert data.summary.ok == 1
    assert captured == []


def test_delete_skips_index_enqueue_when_flush_disabled(
    monkeypatch: pytest.MonkeyPatch,
) -> None:
    """flush 总开关关闭（无消费者）：不入队，删除本身不受影响。"""
    db = _db()
    captured = _index_patches(monkeypatch, enabled=False)
    aid = _seed_skill(db, asset_id="skill-1")

    data = admin_batch_delete_assets_service(
        auth=_sys_admin(), db=db, storage=_StorageStub(), asset_ids=[aid]
    )

    assert data.summary.ok == 1
    assert captured == []


def test_delete_hook_degrades_silently_without_redis(
    monkeypatch: pytest.MonkeyPatch,
) -> None:
    """Redis 不可用：挂点静默跳过（挂点内部吞掉），删除成功不报错。"""
    db = _db()

    def no_redis_client():
        return None

    monkeypatch.setattr(
        "plugins_market.core.redis_client.get_shared_redis_client", no_redis_client
    )
    from plugins_market.services import plugin as plugin_service

    monkeypatch.setattr(plugin_service.settings, "retrieval_index_flush_enabled", True)

    def _fail_enqueue(*args, **kwargs):  # 不应被调用
        raise AssertionError("enqueue must not be called without redis")

    monkeypatch.setattr(
        "plugins_market.retrieval.index_flush.enqueue_index_changes", _fail_enqueue
    )
    aid = _seed_skill(db, asset_id="skill-1")

    data = admin_batch_delete_assets_service(
        auth=_sys_admin(), db=db, storage=_StorageStub(), asset_ids=[aid]
    )

    assert data.summary.ok == 1


# ────────────────────────── 路由级 ──────────────────────────


def _route_client(
    monkeypatch: pytest.MonkeyPatch,
    db,
    storage,
    auth: AuthContext,
    audit_calls: Optional[List] = None,
):
    app = FastAPI()
    app.include_router(plugin_router, prefix="/api/v1")

    def override_auth() -> AuthContext:
        return auth

    def override_db():
        return db

    def override_storage():
        return storage

    app.dependency_overrides[require_auth] = override_auth
    app.dependency_overrides[get_db] = override_db
    app.dependency_overrides[get_storage_client] = override_storage
    if audit_calls is not None:
        from plugins_market.routers import plugin as router_module

        def fake_audit_log(*args, **kwargs):
            audit_calls.append({"args": args, "kwargs": kwargs})

        monkeypatch.setattr(router_module, "audit_log", fake_audit_log)
    return TestClient(app)


def test_route_rejects_non_admin(monkeypatch: pytest.MonkeyPatch) -> None:
    db = _db()
    _index_patches(monkeypatch, enabled=False)
    client = _route_client(monkeypatch, db, _StorageStub(), _mod_admin())
    resp = client.post("/api/v1/plugins/batch-delete", json={"asset_ids": ["skill-1"]})
    assert resp.status_code == 403


def test_route_validates_request(monkeypatch: pytest.MonkeyPatch) -> None:
    db = _db()
    _index_patches(monkeypatch, enabled=False)
    client = _route_client(monkeypatch, db, _StorageStub(), _sys_admin())
    # 空列表
    resp = client.post("/api/v1/plugins/batch-delete", json={"asset_ids": []})
    assert resp.status_code == 422
    # 全部为空/纯空白 ID：须 422，而不是 200 + total=0
    resp = client.post("/api/v1/plugins/batch-delete", json={"asset_ids": ["", "  "]})
    assert resp.status_code == 422
    # 超过配置的上限（monkeypatch 到 2，传 3 个）
    from plugins_market.core.config import settings

    monkeypatch.setattr(settings, "admin_batch_delete_max_assets", 2)
    resp = client.post(
        "/api/v1/plugins/batch-delete", json={"asset_ids": ["a1", "a2", "a3"]}
    )
    assert resp.status_code == 422


def test_route_returns_summary_and_writes_audit(monkeypatch: pytest.MonkeyPatch) -> None:
    db = _db()
    _index_patches(monkeypatch, enabled=False)
    aid1 = _seed_skill(db, asset_id="skill-1")
    aid2 = _seed_skill(db, asset_id="skill-2", publisher_id="publisher-2")

    audit_calls: List[dict] = []
    client = _route_client(monkeypatch, db, _StorageStub(), _sys_admin(), audit_calls)
    resp = client.post(
        "/api/v1/plugins/batch-delete",
        json={"asset_ids": [aid1, "missing-1", aid2], "reason": "违规内容清理"},
    )

    assert resp.status_code == 200
    body = resp.json()
    assert body["code"] == 200
    assert body["data"]["summary"] == {"total": 3, "ok": 2, "failed": 1}
    by_id = {item["asset_id"]: item for item in body["data"]["results"]}
    assert by_id[aid1]["status"] == "deleted"
    assert by_id["missing-1"]["status"] == "error"
    assert by_id["missing-1"]["error"] == "plugin_not_found"

    # 审计：1 条汇总（PARTIAL_FAILED）+ 每条成功 1 条 DELETE 留痕
    deletes = [c for c in audit_calls if c["kwargs"].get("action") == "DELETE"]
    assert len(deletes) == 3
    summary_entry = None
    for c in deletes:
        if c["kwargs"].get("extra", {}).get("batch") is True and not c["kwargs"].get("resource_id"):
            summary_entry = c
    assert summary_entry is not None
    assert summary_entry["kwargs"]["result"] == "PARTIAL_FAILED"
    assert summary_entry["kwargs"]["detail"].startswith("批量删除资产完成，成功 2 个")
    assert "违规内容清理" in summary_entry["kwargs"]["detail"]
    item_entries = [c for c in deletes if c["kwargs"].get("resource_id")]
    assert {c["kwargs"]["resource_id"] for c in item_entries} == {aid1, aid2}
    for entry in item_entries:
        assert entry["kwargs"]["event_type"] == "SKILL_MANAGE"
        assert entry["kwargs"]["resource_version"] == "all"
        assert entry["kwargs"]["extra"]["batch"] is True


def test_route_success_all(monkeypatch: pytest.MonkeyPatch) -> None:
    db = _db()
    _index_patches(monkeypatch, enabled=False)
    aid = _seed_skill(db, asset_id="skill-1")

    audit_calls: List[dict] = []
    client = _route_client(monkeypatch, db, _StorageStub(), _sys_admin(), audit_calls)
    resp = client.post("/api/v1/plugins/batch-delete", json={"asset_ids": [aid]})

    assert resp.status_code == 200
    assert resp.json()["data"]["summary"] == {"total": 1, "ok": 1, "failed": 0}
    deletes = [c for c in audit_calls if c["kwargs"].get("action") == "DELETE"]
    assert len(deletes) == 2
    summary_entry = next(c for c in deletes if not c["kwargs"].get("resource_id"))
    assert summary_entry["kwargs"]["result"] == "SUCCESS"
