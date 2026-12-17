# Copyright (c) Huawei Technologies Co., Ltd. 2026. All rights reserved.

"""索引 GC 时间+数量双约束(交集语义)与事件源入队挂点回归测试。

- _gc_old_indexes:删除=同时超数量且超龄(交集),保留=最新N个或未超龄;
- enqueue 挂点:publish 成功 / 审核approve-reject 入队,失败不阻断主流程。
"""

from __future__ import annotations

import posixpath
from datetime import datetime, timedelta
from typing import Any, Dict, List

import pytest

from plugins_market.retrieval import daily_rebuild
from plugins_market.retrieval.index_flush import enqueue_index_changes


class _StorageWithDirs:
    """list_keys 返回固定前缀下的目录结构,delete_prefix 记录调用。"""

    def __init__(self, dirs: List[str]) -> None:
        self.dirs = list(dirs)
        self.delete_prefix_calls: List[str] = []

    def list_keys(self, prefix: str) -> List[str]:
        out: List[str] = []
        for d in self.dirs:
            if d.startswith(posixpath.join(prefix.rstrip("/"), "")):
                out.append(posixpath.join(d, "manifest.json"))
        return out

    def delete_prefix(self, prefix: str) -> Dict[str, Any]:
        self.delete_prefix_calls.append(prefix)
        return {"success": True, "deleted": 1, "errors": []}


def _dirs(*names: str) -> List[str]:
    return [posixpath.join("skills-index", name) for name in names]


def test_gc_deletes_only_beyond_max_versions_without_age() -> None:
    """max_age_seconds=None:仅数量约束(同旧语义)。"""
    storage = _StorageWithDirs(_dirs("20260101010101", "20260102010101", "20260103010101"))
    getattr(daily_rebuild, "_gc_old_indexes")(storage, "skills-index", max_versions=2)
    # 最新2个保留,最旧1个删除
    assert storage.delete_prefix_calls == [posixpath.join("skills-index", "20260101010101", "")]


def test_gc_age_floor_extends_window_for_high_frequency() -> None:
    """交集语义核心场景:高频发版(超数量)但未超龄的版本保留。

    5 个版本、数量上限 2(覆盖极短)、时间窗 7 天:第 3-5 个虽超数量,
    但 8 天内 → 保留,回退窗口被时间约束托底(修复回退窗口过短)。
    """
    now = datetime.now(getattr(daily_rebuild, "_CN_TZ"))
    names = [(now - timedelta(days=d)).strftime("%Y%m%d%H%M%S") for d in (0, 1, 2, 3, 4)]
    storage = _StorageWithDirs(_dirs(*names))
    getattr(daily_rebuild, "_gc_old_indexes")(
        storage, "skills-index", max_versions=2, max_age_seconds=7 * 24 * 3600
    )
    # 全部在 7 天内且无超龄项:数量超限但未超龄 → 交集不删,窗口托底到 7 天
    assert storage.delete_prefix_calls == []


def test_gc_keeps_count_window_when_low_frequency() -> None:
    """低频场景:数量内但超龄的目录保留(数量约束维持原窗口,不被时间砍短)。"""
    now = datetime.now(getattr(daily_rebuild, "_CN_TZ"))
    old = (now - timedelta(days=30)).strftime("%Y%m%d%H%M%S")
    fresh = now.strftime("%Y%m%d%H%M%S")
    storage = _StorageWithDirs(_dirs(fresh, old))
    # 数量上限 5 内;old 30 天超龄但未超数量 → 交集不删(每日全量可回退半年)
    getattr(daily_rebuild, "_gc_old_indexes")(
        storage, "skills-index", max_versions=5, max_age_seconds=7 * 24 * 3600
    )
    assert storage.delete_prefix_calls == []


def test_gc_age_constraint_disabled_with_zero() -> None:
    """max_age_seconds=0:关闭时间约束,仅数量。"""
    now = datetime.now(getattr(daily_rebuild, "_CN_TZ"))
    old = (now - timedelta(days=30)).strftime("%Y%m%d%H%M%S")
    fresh = now.strftime("%Y%m%d%H%M%S")
    storage = _StorageWithDirs(_dirs(fresh, old))
    getattr(daily_rebuild, "_gc_old_indexes")(
        storage, "skills-index", max_versions=1, max_age_seconds=0
    )
    # 仅数量:超出最新1个的 old 删
    assert storage.delete_prefix_calls == [posixpath.join("skills-index", old, "")]


def test_gc_skips_non_timestamp_dir_names_for_age() -> None:
    """非时间戳命名的目录(历史格式)不参与龄期判定,仅按数量约束兜底。

    0000legacy 字典序最旧(排"最老");交集语义 keep = dirs[:N] ∪ 未超龄:
    - 数量 2:keep = {fresh, old} ∪ {fresh},0000legacy 超数量且无法判龄 → 删
      (old 虽超龄 30d>7d,但在数量 keep 内 → 保留,交集语义正确行为)
    """
    now = datetime.now(getattr(daily_rebuild, "_CN_TZ"))
    fresh = now.strftime("%Y%m%d%H%M%S")
    old = (now - timedelta(days=30)).strftime("%Y%m%d%H%M%S")
    storage = _StorageWithDirs(_dirs(fresh, old, "0000legacy"))
    getattr(daily_rebuild, "_gc_old_indexes")(
        storage, "skills-index", max_versions=2, max_age_seconds=7 * 24 * 3600
    )
    assert storage.delete_prefix_calls == [posixpath.join("skills-index", "0000legacy", "")]



def test_gc_deletes_when_beyond_both_constraints() -> None:
    """真删除场景:同时超出数量上限且超过时间窗的目录删除。"""
    now = datetime.now(getattr(daily_rebuild, "_CN_TZ"))
    names = [(now - timedelta(days=d)).strftime("%Y%m%d%H%M%S") for d in (0, 1, 8, 9, 10)]
    storage = _StorageWithDirs(_dirs(*names))
    # 数量 3 保留最新3个(idx 0-2,含8天前的 idx2:数量内即保留);超数量 idx3,4
    # 且超龄(9,10天>7天) → 交集删除
    getattr(daily_rebuild, "_gc_old_indexes")(
        storage, "skills-index", max_versions=3, max_age_seconds=7 * 24 * 3600
    )
    assert sorted(storage.delete_prefix_calls) == sorted(
        [posixpath.join("skills-index", names[3], ""), posixpath.join("skills-index", names[4], "")]
    )


class _RedisCapture:
    """记录 enqueue 目标命令的桩。"""

    def __init__(self) -> None:
        self.sadd_calls: List[tuple] = []

    def sadd(self, key: str, *values: str) -> int:
        self.sadd_calls.append((key, values))
        return len(values)


class _AssetStub:
    """挂点用的资产桩(skill/plugin 形态)。"""

    def __init__(self, **kw) -> None:
        self.plugin_type = kw.get("plugin_type", "skill")
        self.asset_type = kw.get("asset_type", "plugin")
        self.asset_id = kw.get("asset_id", "aid-1")
        self.publisher_id = kw.get("publisher_id", "pid-1")
        self.name = kw.get("name", "demo-skill")
        self.public_latest_version = kw.get("public_latest_version", "1.2.0")
        self.latest_version = kw.get("latest_version", "1.2.0")


class _MinioStorage:
    """MinIO 桩:验证 s3:// scheme 派生。"""

    config = type("C", (), {"bucket_name": "bkt", "storage_type": "MINIO"})()


class _ObsStorage:
    """OBS 桩:默认 obs:// scheme。"""

    config = type("C", (), {"bucket_name": "bkt", "storage_type": "OBS"})()


def test_enqueue_publish_hook_skips_pending_review(monkeypatch: pytest.MonkeyPatch) -> None:
    """待审核发布(非免审直发)不入队;免审直发按存储类型派生 scheme。"""
    from plugins_market.services import plugin as plugin_service

    captured: List[tuple] = []

    def fake_enqueue(redis_client, group, added_paths=(), removed_paths=()):
        captured.append((group, tuple(added_paths), tuple(removed_paths)))

    monkeypatch.setattr(
        "plugins_market.retrieval.index_flush.enqueue_index_changes", fake_enqueue
    )
    monkeypatch.setattr(
        "plugins_market.core.redis_client.get_shared_redis_client",
        lambda: _RedisCapture(),
    )
    monkeypatch.setattr(plugin_service.settings, "retrieval_index_flush_enabled", True)
    asset = _AssetStub()
    storage = _ObsStorage()
    hook = getattr(plugin_service, "_enqueue_index_change_after_publish")
    # moderated 类型但待审核(免审直发=False):跳过
    hook(storage, asset, "skill", "plugin", "skills/u/a/1.2.0/x.zip", "a", immediately_public=False)
    assert captured == []
    # 免审直发 + 非 moderated 类型:跳过
    hook(storage, asset, "tools", "plugin", "plugins/u/a/1.2.0/x.zip", "a", immediately_public=True)
    assert captured == []
    # 免审直发 + moderated(OBS):入队 add;旧公开版本被取代 → remove
    hook(
        storage, asset, "skill", "plugin", "skills/u/a/1.2.0/x.zip", "a",
        old_public_version="1.1.0", immediately_public=True,
    )
    assert captured == [
        (
            "skill",
            ("obs://bkt/skills/u/a/1.2.0/x.zip",),
            ("obs://bkt/skills/pid-1/aid-1/1.1.0/demo-skill_1.1.0.zip",),
        )
    ]
    captured.clear()
    # MinIO 存储:scheme 派生为 s3://
    hook(storage if False else _MinioStorage(), asset, "skill", "plugin",
         "skills/u/a/1.2.0/x.zip", "a", immediately_public=True)
    assert captured == [("skill", ("s3://bkt/skills/u/a/1.2.0/x.zip",), ())]


def test_enqueue_moderation_hook_adds_new_and_removes_old_on_approve(
    monkeypatch: pytest.MonkeyPatch,
) -> None:
    """审核 approve → add 新公开版本,remove 被取代的旧公开版本(索引每资产一条)。"""
    from plugins_market.services import plugin as plugin_service

    captured: List[tuple] = []

    def fake_enqueue(redis_client, group, added_paths=(), removed_paths=()):
        captured.append((group, tuple(added_paths), tuple(removed_paths)))

    monkeypatch.setattr(
        "plugins_market.retrieval.index_flush.enqueue_index_changes", fake_enqueue
    )
    monkeypatch.setattr(
        "plugins_market.core.redis_client.get_shared_redis_client",
        lambda: _RedisCapture(),
    )
    asset = type(
        "A",
        (),
        {
            "plugin_type": "skill",
            "asset_type": "plugin",
            "asset_id": "aid-1",
            "publisher_id": "pid-1",
            "name": "demo-skill",
            "public_latest_version": "1.2.0",
            "latest_version": "1.2.0",
        },
    )()
    storage = type("S", (), {"config": type("C", (), {"bucket_name": "bkt"})})()
    getattr(plugin_service, "_enqueue_index_change_after_moderation")(storage, asset, "approve")
    assert captured == [
        ("skill", ("obs://bkt/skills/pid-1/aid-1/1.2.0/demo-skill_1.2.0.zip",), ())
    ]


def test_enqueue_moderation_hook_skips_on_reject(monkeypatch: pytest.MonkeyPatch) -> None:
    """审核 reject 不入队:驳回的是 pending 版本,不改公开索引口径。"""
    from plugins_market.services import plugin as plugin_service

    captured: List[tuple] = []

    def fake_enqueue(redis_client, group, added_paths=(), removed_paths=()):
        captured.append((group, tuple(added_paths), tuple(removed_paths)))

    monkeypatch.setattr(
        "plugins_market.retrieval.index_flush.enqueue_index_changes", fake_enqueue
    )
    monkeypatch.setattr(
        "plugins_market.core.redis_client.get_shared_redis_client",
        lambda: _RedisCapture(),
    )
    asset = type(
        "A",
        (),
        {
            "plugin_type": "agent-plugin",
            "asset_type": "agent-plugin",
            "asset_id": "aid-2",
            "publisher_id": "pid-2",
            "name": "demo-agent",
            "public_latest_version": "0.3.0",
            "latest_version": "0.3.0",
        },
    )()
    storage = type("S", (), {"config": type("C", (), {"bucket_name": "bkt"})})()
    getattr(plugin_service, "_enqueue_index_change_after_moderation")(
        storage, asset, "reject", old_public_version="0.2.0"
    )
    assert captured == []


def test_enqueue_hooks_degrade_silently_without_redis(monkeypatch: pytest.MonkeyPatch) -> None:
    """共享 Redis 不可用时挂点静默降级(全量兜底),不抛异常。"""
    from plugins_market.services import plugin as plugin_service

    monkeypatch.setattr(
        "plugins_market.core.redis_client.get_shared_redis_client",
        lambda: None,
    )
    asset = type(
        "A",
        (),
        {
            "plugin_type": "skill",
            "asset_type": "plugin",
            "asset_id": "aid",
            "publisher_id": "pid",
            "name": "n",
            "public_latest_version": "1.0.0",
            "latest_version": "1.0.0",
        },
    )()
    storage = type("S", (), {"config": type("C", (), {"bucket_name": "bkt"})})()
    # 不应抛异常
    getattr(plugin_service, "_enqueue_index_change_after_moderation")(storage, asset, "approve")
    getattr(plugin_service, "_enqueue_index_change_after_publish")(
        storage, asset, "skill", "plugin", "skills/pid/aid/1.0.0/n_1.0.0.zip", "aid",
        immediately_public=True,
    )
