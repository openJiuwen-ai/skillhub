# Copyright (c) Huawei Technologies Co., Ltd. 2026. All rights reserved.

"""Thin wrapper around IndexManager.search with graceful degradation.

Returns a ranked item_id list, or None when the retrieval system is unavailable
(caller should fall back to MySQL LIKE).
"""

from typing import List, Optional

from plugins_market.core.logging import get_logger
from plugins_market.core.moderation import AGENT_ASSET_PLUGIN_TYPES, is_skill_like_plugin_type

logger = get_logger(__name__)

MAX_TOP_K = 500


def plugin_type_to_group(plugin_type: str, *, asset_type: str | None = None) -> str:
    """Route a list query to its independent retrieval group.

    Agent asset_type takes precedence; Skill/SwarmSkill keep sharing the historical
    skill group, while historical plugin types keep sharing the plugin group.
    """
    normalized_asset_type = (asset_type or "").strip().lower()
    if normalized_asset_type in AGENT_ASSET_PLUGIN_TYPES:
        return normalized_asset_type

    pt = (plugin_type or "").strip()
    if not pt:
        return "plugin"
    parts = [p.strip() for p in pt.split(",") if p.strip()]
    if len(parts) == 1 and parts[0] in AGENT_ASSET_PLUGIN_TYPES:
        return parts[0]
    if any(is_skill_like_plugin_type(p) for p in parts):
        return "skill"
    return "plugin"


def retrieval_search(
    index_manager,
    plugin_type: str,
    query: str,
    method: str = "embedding",
    asset_type: str | None = None,
) -> Optional[List[str]]:
    """Return full ranked candidate list (capped at MAX_TOP_K) or None.

    分页由调用方负责（list_plugins_service 过滤后自行按 page/page_size 切片）。
    此处若按 page*page_size 截断候选，第 1 页的候选数就等于页大小，total 恒
    <= page_size，前端 totalPages 恒为 1，第二页永远翻不到（#280）。
    """
    group = plugin_type_to_group(plugin_type, asset_type=asset_type)
    if not index_manager.is_ready(group):
        logger.info("retrieval_search: index not ready for group=%s, fallback", group)
        return None
    top_k = MAX_TOP_K
    try:
        result = index_manager.search(group, query, top_k, method=method)
        if result is None:
            logger.warning("retrieval_search: None result group=%s query=%r, fallback", group, query)
        return result
    except Exception as exc:
        logger.error("retrieval_search error group=%s query=%r: %s", group, query, exc)
        return None
