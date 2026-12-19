# Copyright (c) Huawei Technologies Co., Ltd. 2026. All rights reserved.

"""审核待办批量处置（moderation/batch 与 versions/batch-delete）回归测试。

- 鉴权：仅审核管理员（普通用户 403）；reject 缺原因整批 422 预校验；
- 逐条容错：单条失败回滚本条不中断，summary+results 逐条自描述；
- 批量删除复用单删：审核管理员仅可删待审/审查中版本，最后版本删后整资产删除；
- 搜索：审核待办视图绕过公开检索索引；publisher_name 按字面量 LIKE 匹配；
- 审计写失败不把已生效的审核误报为失败（批量语义的降级硬化）。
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
from plugins_market.core.moderation import MODERATION_APPROVED, MODERATION_PENDING
from plugins_market.core.publish_result import (
    PUBLISH_RESULT_PENDING_MODERATION,
    PUBLISH_RESULT_SUCCESS,
)
from plugins_market.core.s3_storage_client import get_storage_client
from plugins_market.core.viewer_context import ViewerContext
from plugins_market.models.base import Base
from plugins_market.models.market_assets import (
    MarketAssetDB,
    MarketAssetVersionDB,
)
from plugins_market.repositories.market_assets_repository import MarketAssetRepository
from plugins_market.routers.plugin import router as plugin_router
from plugins_market.schemas.plugin import PluginListQuery
from plugins_market.services.plugin import (
    delete_pending_versions_batch_service,
    list_plugins_service,
    moderate_skill_asset_service,
    moderate_skill_assets_batch_service,
)
from plugins_market.schemas.plugin import (
    PendingVersionBatchDeleteItem,
    SkillModerationBatchItem,
)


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


def _mod_admin(user_id: str = "mod-admin") -> AuthContext:
    return AuthContext(
        is_admin=False,
        acting_user_id=user_id,
        acting_user_name=user_id,
        is_market_moderation_admin=True,
    )


def _normal_user(user_id: str = "user-1") -> AuthContext:
    return AuthContext(
        is_admin=False,
        acting_user_id=user_id,
        acting_user_name=user_id,
    )


def _agent_asset(
    *,
    asset_id: str,
    publisher_id: str = "publisher-1",
    publisher_name: Optional[str] = None,
    name: Optional[str] = None,
    moderation_status: str = MODERATION_PENDING,
    publish_result: str = PUBLISH_RESULT_PENDING_MODERATION,
    public_latest_version: Optional[str] = None,
) -> MarketAssetDB:
    resolved_name = name or f"demo-{asset_id}"
    return MarketAssetDB(
        asset_id=asset_id,
        asset_type="agent-plugin",
        name=resolved_name,
        display_name=resolved_name,
        short_desc="pending-batch-test",
        publisher_id=publisher_id,
        publisher_name=publisher_name or publisher_id,
        status="PUBLISHED",
        plugin_type="agent-plugin",
        publish_result=publish_result,
        public_latest_version=public_latest_version,
        latest_version="1.0.0",
        moderation_status=moderation_status,
        visibility="public",
        view_count=0,
        install_count=0,
        like_count=0,
        star_count=0,
        review_count=0,
        average_rating=8.0,
        create_time=1,
        update_time=1,
    )


def _version(
    *,
    asset_id: str,
    version: str = "1.0.0",
    moderation_status: str = MODERATION_PENDING,
    publish_result: str = PUBLISH_RESULT_PENDING_MODERATION,
) -> MarketAssetVersionDB:
    return MarketAssetVersionDB(
        version_id=f"ver-{asset_id}-{version}",
        asset_id=asset_id,
        version=version,
        status="ACTIVE",
        create_time=1,
        file_path=f"path/{asset_id}/{version}/pkg.zip",
        moderation_status=moderation_status,
        publish_result=publish_result,
        has_icon=False,
    )


def _seed_pending(
    db,
    *,
    asset_id: str,
    publisher_id: str = "publisher-1",
    publisher_name: Optional[str] = None,
    version: str = "1.0.0",
    moderation_status: str = MODERATION_PENDING,
    publish_result: str = PUBLISH_RESULT_PENDING_MODERATION,
) -> str:
    asset = _agent_asset(
        asset_id=asset_id,
        publisher_id=publisher_id,
        publisher_name=publisher_name,
        moderation_status=moderation_status,
        publish_result=publish_result,
    )
    db.add(asset)
    db.add(
        _version(
            asset_id=asset_id,
            version=version,
            moderation_status=moderation_status,
            publish_result=publish_result,
        )
    )
    db.commit()
    return asset.asset_id


def _index_patches(monkeypatch: pytest.MonkeyPatch, *, enabled: bool = False):
    """挂点入队补丁：捕获 enqueue 调用，Redis 桩，flush 开关。"""
    from plugins_market.services import plugin as plugin_service

    captured: List[tuple] = []

    def fake_enqueue(redis_client, group, added_paths=(), removed_paths=()):
        captured.append((group, tuple(added_paths), tuple(removed_paths)))

    monkeypatch.setattr(
        "plugins_market.retrieval.index_flush.enqueue_index_changes", fake_enqueue
    )

    def fake_redis_client():
        return None

    monkeypatch.setattr(
        "plugins_market.core.redis_client.get_shared_redis_client", fake_redis_client
    )
    monkeypatch.setattr(plugin_service.settings, "retrieval_index_flush_enabled", enabled)
    return captured


@pytest.fixture(autouse=True)
def _no_listing_refresh(monkeypatch: pytest.MonkeyPatch):
    """审批通过后的公开列表字段刷新依赖存储对象读取，测试统一打桩。"""
    monkeypatch.setattr(
        "plugins_market.services.plugin._refresh_skill_asset_listing_fields_from_public_artifact",
        lambda **kwargs: None,
    )


# ────────────────────────── 批量审核（service 级） ──────────────────────────


@pytest.mark.parametrize("ctx_factory", [_normal_user])
def test_batch_moderation_requires_moderation_admin(ctx_factory) -> None:
    """普通用户（非审核管理员）整批 403，不进入逐条执行。"""
    db = _db()
    with pytest.raises(HTTPException) as exc_info:
        moderate_skill_assets_batch_service(
            action="approve",
            reason=None,
            items=[SkillModerationBatchItem(asset_id="a-1", version="1.0.0")],
            auth=ctx_factory(),
            db=db,
            storage=_StorageStub(),
        )
    assert exc_info.value.status_code == 403


def test_batch_moderation_reject_requires_reason_upfront() -> None:
    """reject 缺原因整批 422 预校验：一条都不执行。"""
    db = _db()
    aid = _seed_pending(db, asset_id="a-reason")
    from plugins_market.core.errors import BusinessError

    with pytest.raises(BusinessError) as exc_info:
        moderate_skill_assets_batch_service(
            action="reject",
            reason="   ",
            items=[SkillModerationBatchItem(asset_id=aid, version="1.0.0")],
            auth=_mod_admin(),
            db=db,
            storage=_StorageStub(),
        )
    assert exc_info.value.status_code == 422


def test_batch_moderation_mixed_batch_reports_per_item_results(
    monkeypatch: pytest.MonkeyPatch,
) -> None:
    """1 条可审 + 1 条不存在 + 1 条已过审：200 语义，summary (3,2,1)，逐条自描述。

    已过审版本再批量通过走单审服务的幂等口径（返回当前态，计成功不报错）。
    """
    db = _db()
    _index_patches(monkeypatch)
    aid_ok = _seed_pending(db, asset_id="a-ok")
    aid_approved = _seed_pending(
        db,
        asset_id="a-approved",
        moderation_status=MODERATION_APPROVED,
        publish_result=PUBLISH_RESULT_SUCCESS,
    )

    data = moderate_skill_assets_batch_service(
        action="approve",
        reason=None,
        items=[
            SkillModerationBatchItem(asset_id=aid_ok, version="1.0.0"),
            SkillModerationBatchItem(asset_id="missing-1", version="1.0.0"),
            SkillModerationBatchItem(asset_id=aid_approved, version="1.0.0"),
        ],
        auth=_mod_admin(),
        db=db,
        storage=_StorageStub(),
    )

    assert data.summary.total == 3
    assert data.summary.ok == 2
    assert data.summary.failed == 1
    by_id = {item.asset_id: item for item in data.results}
    assert by_id[aid_ok].status == "moderated"
    assert by_id[aid_ok].moderation_status == MODERATION_APPROVED
    assert by_id["missing-1"].status == "error"
    assert by_id["missing-1"].status_code == 404
    # 幂等口径：已过审的返回当前态
    assert by_id[aid_approved].status == "moderated"
    assert by_id[aid_approved].publish_result == PUBLISH_RESULT_SUCCESS

    repo = MarketAssetRepository(db)
    asset = repo.get_by_asset_id(aid_ok)
    assert asset is not None
    assert (asset.moderation_status or "").upper() == MODERATION_APPROVED


def test_batch_moderation_audit_failure_does_not_flip_success(
    monkeypatch: pytest.MonkeyPatch,
) -> None:
    """审计写失败（业务已 commit）不得把成功项误报为失败：降级为告警。"""
    db = _db()
    _index_patches(monkeypatch)
    aid = _seed_pending(db, asset_id="a-auditfail")

    from plugins_market.services import plugin as plugin_service

    def broken_audit_log(*args, **kwargs):
        raise RuntimeError("audit store down")

    monkeypatch.setattr(plugin_service, "audit_log", broken_audit_log)

    data = moderate_skill_assets_batch_service(
        action="approve",
        reason=None,
        items=[SkillModerationBatchItem(asset_id=aid, version="1.0.0")],
        auth=_mod_admin(),
        db=db,
        storage=_StorageStub(),
    )

    assert data.summary.ok == 1
    assert data.summary.failed == 0
    repo = MarketAssetRepository(db)
    asset = repo.get_by_asset_id(aid)
    assert asset is not None
    assert (asset.moderation_status or "").upper() == MODERATION_APPROVED


# ────────────────────────── 批量删除（service 级） ──────────────────────────


def test_batch_delete_pending_versions_requires_moderation_admin() -> None:
    """普通用户整批 403。"""
    db = _db()
    with pytest.raises(HTTPException) as exc_info:
        delete_pending_versions_batch_service(
            items=[PendingVersionBatchDeleteItem(asset_id="a-1", version="1.0.0")],
            auth=_normal_user(),
            db=db,
            storage=_StorageStub(),
        )
    assert exc_info.value.status_code == 403


def test_batch_delete_pending_version_removes_asset_when_last(
    monkeypatch: pytest.MonkeyPatch,
) -> None:
    """删最后一个待审版本 -> 版本与资产行都删除；asset_deleted 标志为 True。"""
    db = _db()
    _index_patches(monkeypatch)
    aid = _seed_pending(db, asset_id="a-del-last")

    data = delete_pending_versions_batch_service(
        items=[PendingVersionBatchDeleteItem(asset_id=aid, version="1.0.0")],
        auth=_mod_admin(),
        db=db,
        storage=_StorageStub(),
    )

    assert data.summary.total == 1
    assert data.summary.ok == 1
    assert data.results[0].status == "deleted"
    assert data.results[0].asset_deleted is True
    repo = MarketAssetRepository(db)
    assert repo.get_by_asset_id(aid) is None


def test_batch_delete_pending_version_keeps_asset_with_other_versions(
    monkeypatch: pytest.MonkeyPatch,
) -> None:
    """资产仍有其他版本时只删指定版本，资产行保留。"""
    db = _db()
    _index_patches(monkeypatch)
    aid = _seed_pending(db, asset_id="a-del-one")
    db.add(
        _version(
            asset_id=aid,
            version="2.0.0",
            moderation_status=MODERATION_APPROVED,
            publish_result=PUBLISH_RESULT_SUCCESS,
        )
    )
    db.commit()

    data = delete_pending_versions_batch_service(
        items=[PendingVersionBatchDeleteItem(asset_id=aid, version="1.0.0")],
        auth=_mod_admin(),
        db=db,
        storage=_StorageStub(),
    )

    assert data.summary.ok == 1
    assert data.results[0].asset_deleted is False
    repo = MarketAssetRepository(db)
    assert repo.get_by_asset_id(aid) is not None


def test_batch_delete_rejects_approved_version(
    monkeypatch: pytest.MonkeyPatch,
) -> None:
    """已通过审核的版本不可删（409 逐条自描述），其余条目不受影响。"""
    db = _db()
    _index_patches(monkeypatch)
    aid_pending = _seed_pending(db, asset_id="a-p2")
    aid_approved = _seed_pending(
        db,
        asset_id="a-approved2",
        moderation_status=MODERATION_APPROVED,
        publish_result=PUBLISH_RESULT_SUCCESS,
    )

    data = delete_pending_versions_batch_service(
        items=[
            PendingVersionBatchDeleteItem(asset_id=aid_approved, version="1.0.0"),
            PendingVersionBatchDeleteItem(asset_id=aid_pending, version="1.0.0"),
        ],
        auth=_mod_admin(),
        db=db,
        storage=_StorageStub(),
    )

    assert data.summary.total == 2
    assert data.summary.ok == 1
    assert data.summary.failed == 1
    by_id = {item.asset_id: item for item in data.results}
    assert by_id[aid_approved].status == "error"
    assert by_id[aid_approved].status_code == 409
    assert by_id[aid_pending].status == "deleted"


def test_batch_delete_dedup_preserves_order(monkeypatch: pytest.MonkeyPatch) -> None:
    """重复 (asset_id, version) 去重保序；total 按去重后计。"""
    db = _db()
    _index_patches(monkeypatch)
    aid = _seed_pending(db, asset_id="a-dup")

    data = delete_pending_versions_batch_service(
        items=[
            PendingVersionBatchDeleteItem(asset_id=aid, version="1.0.0"),
            PendingVersionBatchDeleteItem(asset_id=aid, version="1.0.0"),
        ],
        auth=_mod_admin(),
        db=db,
        storage=_StorageStub(),
    )

    assert data.summary.total == 1
    assert data.summary.ok == 1


def test_batch_delete_retry_is_idempotent(monkeypatch: pytest.MonkeyPatch) -> None:
    """重试幂等：已删版本再删报 not found 明细，不抛错。"""
    db = _db()
    _index_patches(monkeypatch)
    aid = _seed_pending(db, asset_id="a-retry")

    first = delete_pending_versions_batch_service(
        items=[PendingVersionBatchDeleteItem(asset_id=aid, version="1.0.0")],
        auth=_mod_admin(),
        db=db,
        storage=_StorageStub(),
    )
    assert first.summary.ok == 1

    second = delete_pending_versions_batch_service(
        items=[PendingVersionBatchDeleteItem(asset_id=aid, version="1.0.0")],
        auth=_mod_admin(),
        db=db,
        storage=_StorageStub(),
    )
    assert second.summary.ok == 0
    assert second.results[0].status == "error"
    assert second.results[0].status_code == 404


# ────────────────────────── 搜索（审核待办视图） ──────────────────────────


def test_pending_queue_search_bypasses_retrieval_index(monkeypatch: pytest.MonkeyPatch):
    """审核管理员 + PENDING 视图的 keyword 搜索必须绕过公开检索索引，走 DB LIKE。

    索引对待审资产通常无命中（或状态滞后），若走索引会直接返回空页且不退回
    SQL，导致待办队列搜索漏项。此处用「检索返回 None（不可用）」与「检索
    返回空」两种形态断言都不得被调用。
    """
    db = _db()
    _seed_pending(db, asset_id="a-search", publisher_id="publisher-9")
    asset = db.query(MarketAssetDB).filter_by(asset_id="a-search").one()
    asset.display_name = "可搜索的待审资产"
    db.commit()

    from plugins_market.services import plugin as plugin_service

    calls: List[tuple] = []

    def must_not_be_called(*args, **kwargs):
        calls.append((args, kwargs))
        return []

    monkeypatch.setattr(plugin_service, "retrieval_search", must_not_be_called)

    viewer = ViewerContext(
        user_id="sys-admin",
        user_login="sys-admin",
        is_system_admin=True,
    )
    result = list_plugins_service(
        PluginListQuery(
            page=1,
            page_size=20,
            plugin_type="agent-plugin",
            moderation_status="PENDING",
            search_keyword="可搜索",
            order_by="update_time",
        ),
        db,
        SimpleNamespaceStorage(),
        viewer=viewer,
    )

    assert calls == [], "审核待办视图不应走公开检索索引"
    assert result.total == 1
    assert result.items[0].asset_id == "a-search"


class SimpleNamespaceStorage:
    """列表服务仅读存储元数据，桩掉即可。"""

    config = type("C", (), {"bucket_name": "bkt", "storage_type": "OBS"})()


def test_publisher_name_like_matches_literal_underscore():
    """publisher_name 含下划线时按字面量匹配：a_b 不命中 aXb，只命中 a_b。"""
    db = _db()
    _seed_pending(db, asset_id="a-pub-lit", publisher_id="p-1", publisher_name="alpha_beta")
    _seed_pending(db, asset_id="a-pub-wild", publisher_id="p-2", publisher_name="alphaXbeta")

    repo = MarketAssetRepository(db)
    viewer = ViewerContext(user_id="sys-admin", user_login="sys-admin", is_system_admin=True)
    rows, total = repo.list_plugins(
        PluginListQuery(
            page=1,
            page_size=20,
            plugin_type="agent-plugin",
            moderation_status="PENDING",
            publisher_name="alpha_beta",
            order_by="update_time",
        ),
        viewer=viewer,
    )

    assert total == 1
    assert rows[0][0].asset_id == "a-pub-lit"


# ────────────────────────── 路由级 ──────────────────────────


def _route_client(
    monkeypatch: pytest.MonkeyPatch,
    db,
    storage,
    auth: AuthContext,
    audit_calls: Optional[List] = None,
):
    app = FastAPI()
    # 与 main.py 同款异常处理器：BusinessError/PublishError -> 标准 4xx 响应
    from plugins_market.core.http_error_logging import register_exception_handlers

    register_exception_handlers(app)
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


def test_route_moderation_batch_writes_summary_audit(monkeypatch: pytest.MonkeyPatch):
    db = _db()
    _index_patches(monkeypatch)
    aid = _seed_pending(db, asset_id="a-route-mod")
    audit_calls: List[dict] = []
    client = _route_client(monkeypatch, db, _StorageStub(), _mod_admin(), audit_calls)

    resp = client.post(
        "/api/v1/plugins/moderation/batch",
        json={
            "action": "approve",
            "items": [{"asset_id": aid, "version": "1.0.0"}],
        },
    )

    assert resp.status_code == 200
    body = resp.json()["data"]
    assert body["summary"]["ok"] == 1
    # 路由层补一条批量汇总审计（SKILL_MANAGE + batch=True）
    summary_audits = [
        c for c in audit_calls
        if c["kwargs"].get("event_type") == "SKILL_MANAGE" and c["kwargs"].get("extra", {}).get("batch")
    ]
    assert len(summary_audits) == 1
    assert summary_audits[0]["kwargs"]["action"] == "APPROVE"


def test_route_moderation_batch_reject_with_reason(monkeypatch: pytest.MonkeyPatch):
    db = _db()
    _index_patches(monkeypatch)
    aid = _seed_pending(db, asset_id="a-route-rej")
    client = _route_client(monkeypatch, db, _StorageStub(), _mod_admin())

    resp = client.post(
        "/api/v1/plugins/moderation/batch",
        json={
            "action": "reject",
            "reason": "测试驳回",
            "items": [{"asset_id": aid, "version": "1.0.0"}],
        },
    )

    assert resp.status_code == 200
    assert resp.json()["data"]["summary"]["ok"] == 1
    repo = MarketAssetRepository(db)
    asset = repo.get_by_asset_id(aid)
    assert asset is not None
    version = db.query(MarketAssetVersionDB).filter_by(asset_id=aid, version="1.0.0").one()
    assert (version.moderation_status or "").upper() == "REJECTED"


def test_route_moderation_batch_reject_without_reason_422(monkeypatch: pytest.MonkeyPatch):
    db = _db()
    _index_patches(monkeypatch)
    aid = _seed_pending(db, asset_id="a-route-noreason")
    client = _route_client(monkeypatch, db, _StorageStub(), _mod_admin())

    resp = client.post(
        "/api/v1/plugins/moderation/batch",
        json={"action": "reject", "items": [{"asset_id": aid, "version": "1.0.0"}]},
    )

    assert resp.status_code == 422


def test_route_batch_delete_rejects_version_all(monkeypatch: pytest.MonkeyPatch):
    """schema 层拒绝 version=all：审核管理员不能借批量接口整资产删除。"""
    db = _db()
    _index_patches(monkeypatch)
    aid = _seed_pending(db, asset_id="a-route-all")
    client = _route_client(monkeypatch, db, _StorageStub(), _mod_admin())

    resp = client.post(
        "/api/v1/plugins/versions/batch-delete",
        json={"items": [{"asset_id": aid, "version": "all"}]},
    )

    assert resp.status_code == 422
    repo = MarketAssetRepository(db)
    assert repo.get_by_asset_id(aid) is not None


def test_route_batch_delete_pending_version(monkeypatch: pytest.MonkeyPatch):
    db = _db()
    _index_patches(monkeypatch)
    aid = _seed_pending(db, asset_id="a-route-del")
    audit_calls: List[dict] = []
    client = _route_client(monkeypatch, db, _StorageStub(), _mod_admin(), audit_calls)

    resp = client.post(
        "/api/v1/plugins/versions/batch-delete",
        json={"items": [{"asset_id": aid, "version": "1.0.0"}]},
    )

    assert resp.status_code == 200
    body = resp.json()["data"]
    assert body["summary"]["ok"] == 1
    assert body["results"][0]["asset_deleted"] is True
    # 路由层留批量汇总 + 每条成功各一条审计
    batch_audits = [
        c for c in audit_calls
        if c["kwargs"].get("extra", {}).get("batch")
    ]
    assert len(batch_audits) >= 2
    repo = MarketAssetRepository(db)
    assert repo.get_by_asset_id(aid) is None


def test_route_batch_limit_422(monkeypatch: pytest.MonkeyPatch):
    """items 超过 settings.pending_batch_max_items 时 schema 层 422。"""
    from plugins_market.core.config import settings as app_settings

    monkeypatch.setattr(app_settings, "pending_batch_max_items", 2)
    db = _db()
    _index_patches(monkeypatch)
    _seed_pending(db, asset_id="a-limit-1")
    client = _route_client(monkeypatch, db, _StorageStub(), _mod_admin())

    resp = client.post(
        "/api/v1/plugins/moderation/batch",
        json={
            "action": "approve",
            "items": [
                {"asset_id": "x-1", "version": "1.0.0"},
                {"asset_id": "x-2", "version": "1.0.0"},
                {"asset_id": "x-3", "version": "1.0.0"},
            ],
        },
    )

    assert resp.status_code == 422


def test_route_batch_moderation_forbidden_for_normal_user(monkeypatch: pytest.MonkeyPatch):
    db = _db()
    _index_patches(monkeypatch)
    client = _route_client(monkeypatch, db, _StorageStub(), _normal_user())

    resp = client.post(
        "/api/v1/plugins/moderation/batch",
        json={"action": "approve", "items": [{"asset_id": "x-1", "version": "1.0.0"}]},
    )

    assert resp.status_code == 403
