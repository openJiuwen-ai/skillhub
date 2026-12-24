package com.openjiuwen.common.search;

import java.util.List;

/** 已回表校验的有序检索结果；最多50项，市场完整分页与总数由业务接口处理。 */
public record AssetSearchResult(List<Hit> hits, boolean degraded, boolean sqlFallbackRequired) {
    /** 防御性复制，禁止调用方改变融合顺序。 */
    public AssetSearchResult { hits = List.copyOf(hits); }
    /** 兼容既有候选调用；单纯degraded不能表示需要SQL分页兜底。 */
    public AssetSearchResult(List<Hit> hits, boolean degraded) { this(hits, degraded, false); }
    /** versionId 始终来自数据库授权结果，不能使用向量库中的旧版本签发下载链接。 */
    public record Hit(String assetId, String versionId, double score) { }
}
