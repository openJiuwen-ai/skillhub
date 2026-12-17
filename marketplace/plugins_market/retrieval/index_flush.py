# Copyright (c) Huawei Technologies Co., Ltd. 2026. All rights reserved.

"""事件驱动的索引增量 flush 管线(MR-1:管线与调度,暂不接事件源)。

与全量重建(rebuild_all)双轨并行:
- 增量管实时:事件源将资产 item_path 写入 Redis 待处理集合,本模块按配置
  窗口批量消费,基于最新索引版本调用 IndexBuilder.add/delete——只物化与
  嵌入变更项,存量 catalog/向量全部复用。
- 全量管收敛:未接线或漏网的变更由全量重建兜底;增量失败不影响搜索可用
  (旧血缘继续服务),失败条目留在队列,下一窗口自动重试。

队列语义(集合,天然去重):
- 消费 = SMEMBERS → 批量处理 → SREM(成功项)。失败项不 SREM,天然留存
  重试;成功但 SREM 失败 → 下一窗口重复处理,add/delete 对已生效路径
  幂等,安全。
- 同一窗口内同路径既加又删 → 净额抵消(视为窗口内撤销);发新版本的
  "旧删新增"是两条不同路径,不受影响。
- 混合窗口(既有加又有删)先 delete 后 add,产两个版本,避免在
  _IncrementalIndexBuildWorkflow 里扩展树合并逻辑。

与全量的并发约定:
- flush 锁(唯一 owner token + TTL)保证全局单消费者;运行超过单窗软预算
  时剩余 group 顺延下窗(条目未 ACK,自然重试);
- 全量重建锁被持有时本窗让路(全量正在重写基线,叠加做无用功);发布前
  再校验一次基线,发现全量轨在本窗构建期间启动/已发布新版本时弃发本窗
  产物并清理,条目留队,下一窗口基于新基线重试(add/delete 幂等);
- 两轨产出均为"新版本目录 + index:reload 广播",RCU 热加载容忍乱序到达,
  副本可能短暂滞后一个版本,下一条广播即对齐。
"""

from __future__ import annotations

import time
import uuid
from dataclasses import dataclass
from typing import Any, Dict, List, Optional, Sequence, Set, Tuple

from plugins_market.core.logging import get_logger

logger = get_logger(__name__)

# 键名与 daily_rebuild 的锁/流命名保持同族;REBUILD_LOCK_KEY 的键值串
# 必须与 daily_rebuild._REBUILD_LOCK_KEY 一致(全量侧持有即让路)。
_INDEX_FLUSH_LOCK_KEY = "retrieval:index:flush:lock"
_REBUILD_LOCK_KEY = "retrieval:rebuild:lock"
_PENDING_ADD_KEY_TEMPLATE = "retrieval:index:pending-add:{group}"
_PENDING_REMOVE_KEY_TEMPLATE = "retrieval:index:pending-remove:{group}"

# 锁 TTL 必须显著大于单窗最坏执行时长(embedding 429 退避时混合窗口可达
# 十分钟级,且 job 超时(600s)无法终止 executor 线程):正常结束由持有者
# token 校验后立即释放,TTL 只兜底崩溃进程的锁回收,取 1 小时。
_FLUSH_LOCK_TTL_SECONDS = 3600

# 单窗软预算:超时后剩余 group 顺延下窗(条目未 ACK 自然重试);
# 须小于 main.py 的 job 超时(600s),更小于锁 TTL。
_FLUSH_RUN_BUDGET_SECONDS = 540

# 释放锁必须校验持有者,避免 TTL 过期后误删他人新锁(同 playground_state)
_RELEASE_LOCK_LUA = """
if redis.call('get', KEYS[1]) == ARGV[1] then
    return redis.call('del', KEYS[1])
end
return 0
"""


class _BaselineSuperseded(Exception):
    """本窗基线被全量轨超越:弃发产物,条目留队下窗重试。"""


def enqueue_index_changes(
    redis_client: Any,
    group: str,
    added_paths: Sequence[str] = (),
    removed_paths: Sequence[str] = (),
) -> bool:
    """事件源入队入口(审核通过/下架/发版挂点调用)。

    只做 SADD,任何异常仅记 WARNING 不上抛——入队失败的最坏后果是该资产
    晚一个全量周期进索引(等价现状行为),不允许影响审核主流程。
    """
    if redis_client is None:
        return False
    try:
        if added_paths:
            redis_client.sadd(_PENDING_ADD_KEY_TEMPLATE.format(group=group), *added_paths)
        if removed_paths:
            redis_client.sadd(_PENDING_REMOVE_KEY_TEMPLATE.format(group=group), *removed_paths)
        return True
    except Exception as exc:  # noqa: BLE001
        logger.warning("index flush enqueue failed group=%s: %s", group, exc)
        return False


def net_changes(added: Set[str], removed: Set[str]) -> Tuple[List[str], List[str]]:
    """净额计算:同路径既加又删视为窗口内撤销,互相抵消。"""
    common = added & removed
    return sorted(added - common), sorted(removed - common)


@dataclass
class IndexFlushOptions:
    """flush 管线依赖(与全量侧同源构造,见 main.py 装配)。"""

    group_prefixes: Dict[str, str]  # group -> OBS 索引前缀
    storage: Any
    redis_client: Any = None
    index_manager: Any = None
    uri_scheme: str = "obs"
    max_index_versions: int = 168
    # 与全量侧 GC 同源的时间+数量双约束;None 时仅按数量回收(同旧语义)
    max_index_age_seconds: int | None = None
    # 与全量侧 main.py _index_build_config 同源,缺省时增量产物无向量索引
    build_config: Any = None
    builder: Any = None  # IndexBuilder 注入口(测试替身);None 则延迟导入


def _read_members(redis_client: Any, key: str) -> Set[str]:
    try:
        raw = redis_client.smembers(key) or ()
    except Exception as exc:  # noqa: BLE001
        logger.warning("index flush read pending failed key=%s: %s", key, exc)
        return set()
    out: Set[str] = set()
    for item in raw:
        text = item.decode("utf-8") if isinstance(item, (bytes, bytearray)) else str(item)
        if text.strip():
            out.add(text.strip())
    return out


def _ack_processed(redis_client: Any, key: str, members: Set[str]) -> None:
    """窗口处理成功后移除本窗读取到的原始条目(含抵消项)。"""
    if not members:
        return
    try:
        redis_client.srem(key, *members)
    except Exception as exc:  # noqa: BLE001
        # 重复处理幂等,ACK 失败可接受:下窗会再处理一次
        logger.warning("index flush ack failed key=%s: %s", key, exc)


def _rebuild_lock_held(redis_client: Any) -> bool:
    try:
        return bool(redis_client.exists(_REBUILD_LOCK_KEY))
    except Exception as exc:  # noqa: BLE001
        logger.warning("index flush check rebuild lock failed: %s", exc)
        return False


def _acquire_flush_lock(redis_client: Any) -> Optional[str]:
    """以唯一 owner token 抢 flush 锁;返回 token,None 表示未抢到/失败。"""
    owner = uuid.uuid4().hex
    try:
        acquired = redis_client.set(_INDEX_FLUSH_LOCK_KEY, owner, nx=True, ex=_FLUSH_LOCK_TTL_SECONDS)
    except Exception as exc:  # noqa: BLE001
        logger.warning("index flush acquire lock failed: %s", exc)
        return None
    return owner if acquired else None


def _release_flush_lock(redis_client: Any, owner: str) -> None:
    """compare-and-delete:仅删除自己持有的锁,避免 TTL 过期后误删他人新锁。"""
    try:
        redis_client.eval(_RELEASE_LOCK_LUA, 1, _INDEX_FLUSH_LOCK_KEY, owner)
    except Exception as exc:  # noqa: BLE001
        # 锁有 TTL,释放失败只会缩短双消费者防护窗口,记日志即可
        logger.warning("index flush release lock failed: %s", exc)


def _fresh_version_dir(bucket_name: str, group_prefix: str, uri_scheme: str, previous: str) -> str:
    """产出新版本目录;与上一版本目录名同秒撞名时加后缀,字典序仍保持单调。"""
    from plugins_market.retrieval.daily_rebuild import _index_dir_name

    name = _index_dir_name()
    previous_name = str(previous).rstrip("/").split("/")[-1]
    if name == previous_name:
        name = f"{name}i"
    return f"{uri_scheme}://{bucket_name}/{group_prefix.rstrip('/')}/{name}"


def _baseline_superseded(
    storage: Any,
    redis_client: Any,
    group_prefix: str,
    base_dir: str,
    our_dir_names: Sequence[str],
) -> bool:
    """发布前检查:全量重建运行中,或已产出比本窗基线更新的外部版本。

    our_dir_names 为本窗已产出的目录名,需排除,避免把本窗产物误判为
    外部新版本。首个非本窗目录仍是本窗基线 → 基线未被超越。
    """
    from plugins_market.retrieval.daily_rebuild import list_index_dirs

    if _rebuild_lock_held(redis_client):
        return True
    for entry in list_index_dirs(storage, group_prefix):
        if entry.rsplit("/", 1)[-1] in our_dir_names:
            continue
        return entry != base_dir
    return True  # 基线目录已消失(被 GC/清空),按被超越处理


def _discard_version_dirs(storage: Any, group_prefix: str, dir_names: Sequence[str]) -> None:
    """删除本窗弃发的产物目录,避免残留目录成为"最新版本"被 warm-start 误载。"""
    for name in dir_names:
        try:
            storage.delete_prefix(f"{group_prefix.rstrip('/')}/{name}/")
        except Exception as exc:  # noqa: BLE001
            logger.warning("index flush discard version dir failed dir=%s: %s", name, exc)


def _apply_changes(
    options: IndexFlushOptions,
    group: str,
    group_prefix: str,
    added: List[str],
    removed: List[str],
) -> Optional[str]:
    """基于最新索引版本应用增量,返回最新产出的版本目录;无基线时跳过。"""
    from plugins_market.retrieval.daily_rebuild import list_index_dirs, publish_new_index_version
    from plugins_market.retrieval.groups import scanner_type_for_group

    builder = options.builder
    if builder is None:
        from indexing.workflows.index_builder import IndexBuilder  # type: ignore[import]

        builder = IndexBuilder

    storage = options.storage
    bucket_name = storage.config.bucket_name
    dirs = list_index_dirs(storage, group_prefix)
    if not dirs:
        # 无基线索引:等全量首次建立,不做"从零增量"
        logger.warning(
            "index flush group=%s: no existing index under prefix=%s, skip this window",
            group,
            group_prefix,
        )
        return None

    # list_index_dirs 返回相对路径(skills-index/<name>);IndexBuilder 的
    # base_index_dir 必须是完整 URI 才会走 OBS 物化(与 main.py warm-start
    # 的拼法一致),否则被当本地目录,存量 catalog 丢失
    base_dir = dirs[0]
    base_uri = f"{options.uri_scheme}://{bucket_name}/{base_dir}"
    item_type = scanner_type_for_group(group)
    our_dir_names: List[str] = []
    latest = base_uri
    if removed:
        output = _fresh_version_dir(bucket_name, group_prefix, options.uri_scheme, latest)
        our_dir_names.append(output.rsplit("/", 1)[-1])
        latest = builder.delete(removed, latest, output, item_type=item_type, config=options.build_config)
    if added:
        output = _fresh_version_dir(bucket_name, group_prefix, options.uri_scheme, latest)
        our_dir_names.append(output.rsplit("/", 1)[-1])
        latest = builder.add(added, latest, output, item_type=item_type, config=options.build_config)

    if latest and latest != base_uri:
        # 发布前再校验基线:全量轨在本窗构建期间启动/已完成时,本窗产物基于
        # 过期基线,发布会盖掉全量刚收敛的版本——弃发并清理,条目留队重试
        if _baseline_superseded(storage, options.redis_client, group_prefix, base_dir, our_dir_names):
            _discard_version_dirs(storage, group_prefix, our_dir_names)
            raise _BaselineSuperseded(group)
        publish_new_index_version(
            group,
            latest,
            storage=storage,
            group_prefix=group_prefix,
            index_manager=options.index_manager,
            redis_client=options.redis_client,
            max_index_versions=options.max_index_versions,
            max_index_age_seconds=options.max_index_age_seconds,
        )
    return latest


def _flush_group(options: IndexFlushOptions, group: str, group_prefix: str) -> None:
    redis_client = options.redis_client
    add_key = _PENDING_ADD_KEY_TEMPLATE.format(group=group)
    remove_key = _PENDING_REMOVE_KEY_TEMPLATE.format(group=group)
    raw_added = _read_members(redis_client, add_key)
    raw_removed = _read_members(redis_client, remove_key)
    net_added, net_removed = net_changes(raw_added, raw_removed)

    if net_added or net_removed:
        logger.info(
            "index flush begin group=%s added=%d removed=%d",
            group,
            len(net_added),
            len(net_removed),
        )
        try:
            new_path = _apply_changes(options, group, group_prefix, net_added, net_removed)
        except _BaselineSuperseded:
            # 产物已弃发清理,条目留队,下一窗口基于新基线重试(add/delete 幂等)
            logger.info("index flush group=%s: baseline superseded by full rebuild, defer to next window", group)
            return
        except Exception as exc:  # noqa: BLE001
            # 失败条目留在队列,下一窗口自动重试;全量重建兜底收敛
            logger.exception("index flush group=%s failed, entries kept for retry: %s", group, exc)
            return
        if new_path:
            logger.info("index flush published group=%s version=%s", group, new_path)

    # ACK 本窗读取到的全部原始条目:
    # - 纯抵消窗口(净额为空)不清掉会永久滞留队列,每窗空转;
    # - 无基线跳过(返回 None)也 ACK——该场景由全量重建从 DB 兜底,
    #   留队列只会每窗重复告警。
    _ack_processed(redis_client, add_key, raw_added)
    _ack_processed(redis_client, remove_key, raw_removed)


def run_index_flush(options: IndexFlushOptions) -> None:
    """flush 入口:按窗口消费待处理队列,产出增量索引版本并发布。"""
    redis_client = options.redis_client
    if redis_client is None:
        return

    if _rebuild_lock_held(redis_client):
        logger.info("index flush skipped: full rebuild in progress")
        return

    owner = _acquire_flush_lock(redis_client)
    if owner is None:
        logger.info("index flush skipped: another instance holds the flush lock")
        return
    try:
        started = time.monotonic()
        for group, group_prefix in options.group_prefixes.items():
            # 单窗软预算:超时后剩余 group 顺延下窗(条目未 ACK 自然重试),
            # 保证本窗在线程超时/job 超时前收尾,锁不因运行过久过期
            if time.monotonic() - started > _FLUSH_RUN_BUDGET_SECONDS:
                logger.warning(
                    "index flush run budget (%ds) exceeded, defer remaining groups to next window (next=%s)",
                    _FLUSH_RUN_BUDGET_SECONDS,
                    group,
                )
                break
            _flush_group(options, group, group_prefix)
    finally:
        _release_flush_lock(redis_client, owner)


__all__ = [
    "IndexFlushOptions",
    "enqueue_index_changes",
    "net_changes",
    "run_index_flush",
]
