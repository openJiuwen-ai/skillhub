# Copyright (c) Huawei Technologies Co., Ltd. 2026. All rights reserved.

"""索引增量 flush 管线:队列净额、让路全量、ACK/重试语义、混合窗口两版本。

覆盖 MR-1 的行为契约:
- 空队列空转,不触碰索引;
- 全量重建进行中(flush 锁/全量锁被持)让路;
- 处理成功 ACK 原始条目(含抵消项),失败条目留队下窗重试;
- 基线必须是拼好 scheme/bucket 的完整 URI,build_config 透传给
  IndexBuilder.add/delete(缺省时增量产物无向量索引);
- 混合窗口先 delete 后 add,产出两个不同版本目录;
- 发布前基线被全量轨超越时弃发并清理产物,条目留队重试;
- flush 锁 compare-and-delete 释放,不误删他人锁;
- publish_new_index_version(与全量共用的发布函数)的 GC/热载/广播行为。
"""

from __future__ import annotations

import os
import subprocess
import sys
import textwrap
from pathlib import Path
from typing import Any, Dict, List, Set, Tuple

import pytest

from plugins_market.retrieval import daily_rebuild
from plugins_market.retrieval.index_flush import (
    IndexFlushOptions,
    enqueue_index_changes,
    net_changes,
    run_index_flush,
)

ADD_KEY = "retrieval:index:pending-add:skill"
REMOVE_KEY = "retrieval:index:pending-remove:skill"
OTHER_ADD_KEY = "retrieval:index:pending-add:agent-mcp"


class _FakeConfig:
    bucket_name = "bucket-test"


class _FakeStorage:
    config = _FakeConfig()

    def __init__(self) -> None:
        self.delete_prefix_calls: List[str] = []

    def delete_prefix(self, prefix: str) -> Dict[str, Any]:
        self.delete_prefix_calls.append(prefix)
        return {"success": True, "deleted": 0, "errors": []}


class _FakeRedis:
    """dict 实现的最小 Redis 桩:flush 管线用到的命令子集。"""

    def __init__(self) -> None:
        self._sets: Dict[str, Set[str]] = {}
        self._strings: Dict[str, str] = {}
        self.xadd_calls: List[Tuple[str, Dict[str, str]]] = []

    def sadd(self, key: str, *values: str) -> int:
        members = self._sets.setdefault(key, set())
        members.update(values)
        return len(values)

    def srem(self, key: str, *values: str) -> int:
        members = self._sets.get(key, set())
        removed = sum(1 for value in values if value in members)
        for value in values:
            members.discard(value)
        return removed

    def smembers(self, key: str) -> Set[str]:
        return set(self._sets.get(key, set()))

    def set(self, key: str, value: str, nx: bool = False, ex: int | None = None) -> bool | None:
        if nx and key in self._strings:
            return None
        self._strings[key] = value
        return True

    def get(self, key: str) -> str | None:
        return self._strings.get(key)

    def delete(self, *keys: str) -> int:
        count = 0
        for key in keys:
            if key in self._strings or key in self._sets:
                count += 1
            self._strings.pop(key, None)
            self._sets.pop(key, None)
        return count

    def exists(self, *keys: str) -> int:
        return int(any(key in self._strings or key in self._sets for key in keys))

    def eval(self, script: str, numkeys: int, *args: str) -> int:
        # compare-and-delete 语义(与 _RELEASE_LOCK_LUA 对应)
        key, owner = args[0], args[1]
        if self._strings.get(key) == owner:
            self._strings.pop(key, None)
            return 1
        return 0

    def xadd(self, name: str, fields: Dict[str, str]) -> str:
        self.xadd_calls.append((name, dict(fields)))
        return "0-0"


class _RaisingRedis(_FakeRedis):
    def sadd(self, key: str, *values: str) -> int:
        raise RuntimeError("redis down")


class _FakeBuilder:
    """IndexBuilder 替身:记录调用(含 config 透传),可按操作注入失败。"""

    def __init__(self, fail_on: str | None = None) -> None:
        self.delete_calls: List[Dict[str, Any]] = []
        self.add_calls: List[Dict[str, Any]] = []
        self._fail_on = fail_on

    def delete(self, item_paths, base_index_dir, output_dir, *, item_type, config=None) -> str:
        if self._fail_on == "delete":
            raise RuntimeError("delete boom")
        self.delete_calls.append(
            {"paths": list(item_paths), "base": str(base_index_dir), "out": str(output_dir), "config": config}
        )
        return str(output_dir)

    def add(self, item_paths, base_index_dir, output_dir, *, item_type, config=None) -> str:
        if self._fail_on == "add":
            raise RuntimeError("add boom")
        self.add_calls.append(
            {"paths": list(item_paths), "base": str(base_index_dir), "out": str(output_dir), "config": config}
        )
        return str(output_dir)


class _FakeIndexManager:
    def __init__(self) -> None:
        self.load_calls: List[Tuple[str, str]] = []

    def load(self, group: str, index_path: str) -> None:
        self.load_calls.append((group, str(index_path)))


# 真实 list_index_dirs 返回相对路径(不带 scheme/bucket);BASE_DIR 是
# flush 应拼出的完整 URI,桩返回相对形态以覆盖基线补全逻辑
BASE_DIR_RELATIVE = "skills-index/20261207000000"
BASE_DIR = "obs://bucket-test/skills-index/20261207000000"


def _patch_daily_rebuild(monkeypatch: pytest.MonkeyPatch) -> List[Dict[str, Any]]:
    """替换 flush 延迟导入的 daily_rebuild 依赖,返回 publish 记录器。"""
    published: List[Dict[str, Any]] = []

    def fake_list_index_dirs(storage, group_prefix):
        return [BASE_DIR_RELATIVE]

    def fake_publish(group, new_path_str, **kwargs):
        published.append({"group": group, "path": str(new_path_str), "kwargs": kwargs})

    def fake_index_dir_name() -> str:
        return "20261207010101"

    monkeypatch.setattr(daily_rebuild, "list_index_dirs", fake_list_index_dirs)
    monkeypatch.setattr(daily_rebuild, "publish_new_index_version", fake_publish)
    monkeypatch.setattr(daily_rebuild, "_index_dir_name", fake_index_dir_name)
    return published


def _make_options(
    redis_client: _FakeRedis,
    builder: _FakeBuilder,
    index_manager: _FakeIndexManager | None = None,
    storage: _FakeStorage | None = None,
    build_config: Any = None,
) -> IndexFlushOptions:
    return IndexFlushOptions(
        group_prefixes={"skill": "skills-index"},
        storage=storage or _FakeStorage(),
        redis_client=redis_client,
        index_manager=index_manager,
        build_config=build_config,
        builder=builder,
    )


def test_net_changes_cancels_common_and_sorts() -> None:
    added = {"b-skill", "a-skill"}
    removed = {"b-skill", "c-skill"}
    net_added, net_removed = net_changes(added, removed)
    assert net_added == ["a-skill"]
    assert net_removed == ["c-skill"]


def test_enqueue_writes_pending_sets() -> None:
    redis_client = _FakeRedis()
    assert enqueue_index_changes(redis_client, "skill", added_paths=["p1"], removed_paths=["p2"])
    assert redis_client.smembers(ADD_KEY) == {"p1"}
    assert redis_client.smembers(REMOVE_KEY) == {"p2"}


def test_enqueue_without_redis_returns_false() -> None:
    assert enqueue_index_changes(None, "skill", added_paths=["p1"]) is False


def test_enqueue_swallows_redis_errors() -> None:
    redis_client = _RaisingRedis()
    assert enqueue_index_changes(redis_client, "skill", added_paths=["p1"]) is False


def test_flush_empty_queues_is_noop(monkeypatch: pytest.MonkeyPatch) -> None:
    published = _patch_daily_rebuild(monkeypatch)
    redis_client = _FakeRedis()
    builder = _FakeBuilder()
    run_index_flush(_make_options(redis_client, builder))
    assert builder.add_calls == []
    assert builder.delete_calls == []
    assert published == []
    # flush 锁已释放(空转也走完整生命周期)
    assert redis_client.exists("retrieval:index:flush:lock") == 0


def test_flush_yields_when_full_rebuild_holds_lock(monkeypatch: pytest.MonkeyPatch) -> None:
    published = _patch_daily_rebuild(monkeypatch)
    redis_client = _FakeRedis()
    redis_client.set("retrieval:rebuild:lock", "1")
    enqueue_index_changes(redis_client, "skill", added_paths=["p1"])
    builder = _FakeBuilder()
    run_index_flush(_make_options(redis_client, builder))
    assert builder.add_calls == []
    assert published == []
    # 让路不清队列:条目留待下一窗口
    assert redis_client.smembers(ADD_KEY) == {"p1"}


def test_flush_skips_when_flush_lock_held(monkeypatch: pytest.MonkeyPatch) -> None:
    _patch_daily_rebuild(monkeypatch)
    redis_client = _FakeRedis()
    redis_client.set("retrieval:index:flush:lock", "1", nx=True)
    enqueue_index_changes(redis_client, "skill", added_paths=["p1"])
    builder = _FakeBuilder()
    run_index_flush(_make_options(redis_client, builder))
    assert builder.add_calls == []
    assert redis_client.smembers(ADD_KEY) == {"p1"}


def test_flush_add_only_publishes_and_acks(monkeypatch: pytest.MonkeyPatch) -> None:
    published = _patch_daily_rebuild(monkeypatch)
    redis_client = _FakeRedis()
    enqueue_index_changes(redis_client, "skill", added_paths=["p1", "p2"])
    builder = _FakeBuilder()
    build_config = object()
    run_index_flush(_make_options(redis_client, builder, build_config=build_config))
    assert len(builder.add_calls) == 1
    call = builder.add_calls[0]
    assert call["paths"] == ["p1", "p2"]
    # 基线必须是拼好 scheme/bucket 的完整 URI(相对路径会被当本地目录)
    assert call["base"] == BASE_DIR
    # 构建配置须透传(缺省时增量产物无向量索引)
    assert call["config"] is build_config
    assert call["out"].startswith("obs://bucket-test/skills-index/20261207010101")
    assert len(published) == 1
    assert published[0]["group"] == "skill"
    assert published[0]["path"] == call["out"]
    # 成功后 ACK,队列清空
    assert redis_client.smembers(ADD_KEY) == set()


def test_flush_remove_only_calls_delete(monkeypatch: pytest.MonkeyPatch) -> None:
    published = _patch_daily_rebuild(monkeypatch)
    redis_client = _FakeRedis()
    enqueue_index_changes(redis_client, "skill", removed_paths=["p1"])
    builder = _FakeBuilder()
    build_config = object()
    run_index_flush(_make_options(redis_client, builder, build_config=build_config))
    assert builder.add_calls == []
    assert len(builder.delete_calls) == 1
    assert builder.delete_calls[0]["paths"] == ["p1"]
    assert builder.delete_calls[0]["base"] == BASE_DIR
    assert builder.delete_calls[0]["config"] is build_config
    assert len(published) == 1
    assert redis_client.smembers(REMOVE_KEY) == set()


def test_flush_cancelled_paths_are_acked_without_building(monkeypatch: pytest.MonkeyPatch) -> None:
    """同路径既加又删 = 窗口内撤销:不构建、直接 ACK 清掉,避免每窗空转。"""
    published = _patch_daily_rebuild(monkeypatch)
    redis_client = _FakeRedis()
    enqueue_index_changes(redis_client, "skill", added_paths=["p1"], removed_paths=["p1"])
    builder = _FakeBuilder()
    run_index_flush(_make_options(redis_client, builder))
    assert builder.add_calls == []
    assert builder.delete_calls == []
    assert published == []
    assert redis_client.smembers(ADD_KEY) == set()
    assert redis_client.smembers(REMOVE_KEY) == set()


def test_flush_mixed_window_delete_then_add_two_versions(
    monkeypatch: pytest.MonkeyPatch,
) -> None:
    published = _patch_daily_rebuild(monkeypatch)
    redis_client = _FakeRedis()
    enqueue_index_changes(redis_client, "skill", added_paths=["new-path"], removed_paths=["old-path"])
    builder = _FakeBuilder()
    run_index_flush(_make_options(redis_client, builder))
    assert len(builder.delete_calls) == 1
    assert len(builder.add_calls) == 1
    # 先删后加:add 以 delete 的产物为基线
    assert builder.add_calls[0]["base"] == builder.delete_calls[0]["out"]
    # 同秒撞名时两个版本目录必须不同(后缀防呆)
    assert builder.add_calls[0]["out"] != builder.delete_calls[0]["out"]
    # 发布的是 add 的产物(最新版本)
    assert published[0]["path"] == builder.add_calls[0]["out"]
    assert redis_client.smembers(ADD_KEY) == set()
    assert redis_client.smembers(REMOVE_KEY) == set()


def test_flush_failure_keeps_queue_for_retry(monkeypatch: pytest.MonkeyPatch) -> None:
    published = _patch_daily_rebuild(monkeypatch)
    redis_client = _FakeRedis()
    enqueue_index_changes(redis_client, "skill", added_paths=["p1"])
    builder = _FakeBuilder(fail_on="add")
    # 失败不上抛(由 job 层兜底),条目留队
    run_index_flush(_make_options(redis_client, builder))
    assert published == []
    assert redis_client.smembers(ADD_KEY) == {"p1"}
    # 锁已释放,下窗可重试
    assert redis_client.exists("retrieval:index:flush:lock") == 0


def test_flush_ignores_groups_not_in_options(monkeypatch: pytest.MonkeyPatch) -> None:
    _patch_daily_rebuild(monkeypatch)
    redis_client = _FakeRedis()
    enqueue_index_changes(redis_client, "agent-mcp", added_paths=["p1"])
    builder = _FakeBuilder()
    run_index_flush(_make_options(redis_client, builder))
    assert builder.add_calls == []
    assert redis_client.smembers(OTHER_ADD_KEY) == {"p1"}


def test_flush_defers_publish_when_baseline_superseded(monkeypatch: pytest.MonkeyPatch) -> None:
    """全量轨在本窗构建期间发布新版本:弃发并清理产物,条目留队下窗重试。"""
    published = _patch_daily_rebuild(monkeypatch)
    listing_calls = {"n": 0}

    def fake_list_index_dirs(storage, group_prefix):
        listing_calls["n"] += 1
        if listing_calls["n"] == 1:
            return [BASE_DIR_RELATIVE]
        # 全量重建在本窗构建完成后发布了更新的版本
        return ["skills-index/20261207999999", BASE_DIR_RELATIVE]

    monkeypatch.setattr(daily_rebuild, "list_index_dirs", fake_list_index_dirs)
    redis_client = _FakeRedis()
    enqueue_index_changes(redis_client, "skill", added_paths=["p1"])
    builder = _FakeBuilder()
    storage = _FakeStorage()
    run_index_flush(_make_options(redis_client, builder, storage=storage))
    # 已构建但不发布,产物目录被清理(避免残留目录成为"最新版本")
    assert len(builder.add_calls) == 1
    assert published == []
    assert storage.delete_prefix_calls == ["skills-index/20261207010101/"]
    # 条目留队,下一窗口基于新基线重试(add/delete 幂等)
    assert redis_client.smembers(ADD_KEY) == {"p1"}
    # 锁正常释放,下窗可重试
    assert redis_client.exists("retrieval:index:flush:lock") == 0


def test_release_flush_lock_only_deletes_own_lock() -> None:
    """compare-and-delete:不误删他人(TTL 过期后接棒者)持有的锁。"""
    from plugins_market.retrieval.index_flush import (
        _INDEX_FLUSH_LOCK_KEY,
        _release_flush_lock,
    )

    redis_client = _FakeRedis()
    redis_client.set(_INDEX_FLUSH_LOCK_KEY, "other-owner")
    _release_flush_lock(redis_client, "my-owner")
    assert redis_client.get(_INDEX_FLUSH_LOCK_KEY) == "other-owner"

    redis_client.set(_INDEX_FLUSH_LOCK_KEY, "my-owner")
    _release_flush_lock(redis_client, "my-owner")
    assert redis_client.get(_INDEX_FLUSH_LOCK_KEY) is None


def test_publish_new_index_version_gc_load_and_broadcast(
    monkeypatch: pytest.MonkeyPatch,
) -> None:
    gc_calls: List[Dict[str, Any]] = []

    def fake_gc(storage, prefix, max_versions=168, max_age_seconds=None):
        gc_calls.append({"prefix": prefix, "max": max_versions, "age": max_age_seconds})

    monkeypatch.setattr(daily_rebuild, "_gc_old_indexes", fake_gc)
    index_manager = _FakeIndexManager()
    redis_client = _FakeRedis()
    daily_rebuild.publish_new_index_version(
        "skill",
        "obs://bucket-test/skills-index/v9",
        storage=_FakeStorage(),
        group_prefix="skills-index",
        index_manager=index_manager,
        redis_client=redis_client,
        max_index_versions=24,
        max_index_age_seconds=3600,
    )
    assert gc_calls == [{"prefix": "skills-index", "max": 24, "age": 3600}]
    assert index_manager.load_calls == [("skill", "obs://bucket-test/skills-index/v9")]
    assert redis_client.xadd_calls == [
        ("index:reload", {"group": "skill", "index_path": "obs://bucket-test/skills-index/v9"})
    ]


_INCREMENTAL_BUILD_SCRIPT = textwrap.dedent(
    r"""
    import sys
    from pathlib import Path

    sys.path.insert(0, sys.argv[1])
    from indexing.catalog.records import CatalogRecord
    from indexing.workflows.artifacts import build_bm25_artifact_incremental
    from indexing.workflows.tree_ops import build_catalog_records_from_existing


    def record(name):
        return CatalogRecord(
            skill_id=name, worker_id=name, cid=f"Skills.{name}", name=name, description=f"{name} note",
            skill_path=f"/{name}", branch_path=("Skills",), category="", retrieval_text=f"{name} note",
            metadata={}, tags=(name,),
        )


    out = Path(sys.argv[2])
    added = build_catalog_records_from_existing(
        nodes=[{"worker_id": "gamma", "cid": "Skills.gamma"}], records_by_worker={"gamma": record("gamma")}
    )
    base = build_bm25_artifact_incremental(
        records=[record("alpha")], output_path=out / "base.json", existing_index=None
    )
    index = build_bm25_artifact_incremental(
        records=[record("alpha"), *added], output_path=out / "add.json", existing_index=base
    )
    assert index.doc_freqs["gamma"] == 1
    """
)


def test_incremental_build_with_real_retrieval_code(tmp_path: Path) -> None:
    """回归:增量构建须接受带 tags 的目录记录,并为新增的文档建立 BM25 词频。

    retrieval/ 内部是裸顶层导入(indexing.*),放到子进程里运行,避免被本进程 sys.modules 里的
    同名包顶替。目录记录类型不一致曾让增量 flush 每个窗口都抛 TypeError;词频缺失则让新增的
    技能搜不到。
    """
    retrieval_root = Path(__file__).resolve().parents[2] / "retrieval"
    command = [sys.executable, "-c", _INCREMENTAL_BUILD_SCRIPT, str(retrieval_root), str(tmp_path)]
    env = {**os.environ, "PYTHONPATH": "", "PYTHONUTF8": "1"}
    result = subprocess.run(command, cwd=tmp_path, env=env, capture_output=True, encoding="utf-8", timeout=120)
    assert result.returncode == 0, result.stderr
