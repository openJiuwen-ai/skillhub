package com.openjiuwen.distribution.search.model;

import java.util.List;

/** 已有向量及复用判据，供下一步索引构建按text_hash/model_version决定是否重新向量化。 */
public record StoredVector(String assetId, String versionId, String textHash, String modelVersion, List<Float> embedding) {
    /** 防御性复制。 */
    public StoredVector { embedding = List.copyOf(embedding); }
}
