package com.openjiuwen.distribution.search.model;

import java.util.List;
import java.util.Objects;

/** 文档与一条向量的明确对应关系，禁止因批量下标错位把向量写到其他资产。 */
public record VectorRecord(SearchDocument document, List<Float> embedding) {
    /** 复制向量，调用方不能在异步写入期间修改内容。 */
    public VectorRecord { Objects.requireNonNull(document); embedding = List.copyOf(embedding); }
}
