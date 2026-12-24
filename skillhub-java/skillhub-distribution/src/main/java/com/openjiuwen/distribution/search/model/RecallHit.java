package com.openjiuwen.distribution.search.model;

/** 单路或融合候选，仅在资产开放模块内部使用，不能直接作为授权或下载结果。 */
public record RecallHit(String assetId, double score) {
    /** 保证主键和排序分数有效，拒绝异常依赖返回的非有限数。 */
    public RecallHit {
        if (assetId == null || !assetId.matches("[A-Za-z0-9_-]{1,50}") || !Double.isFinite(score)) {
            throw new IllegalArgumentException("检索候选字段不合法");
        }
    }
}
