package com.openjiuwen.distribution.search.client;

import com.openjiuwen.distribution.search.model.*;
import com.openjiuwen.common.search.SearchFilter;
import java.util.*;
import java.util.function.Consumer;

/** 关键词索引契约，只接受构建端提供的派生文档，不读写业务表。 */
public interface Bm25IndexClient {
    /** 未加载完整索引的冷节点不可把空结果当作检索已成功。 */
    boolean isReady();
    /** 按资产ID幂等更新一批文本和标量。 */
    void upsert(List<SearchDocument> documents);
    /** 幂等清除资产ID。 */
    void delete(Collection<String> assetIds);
    /** 使用与建索引相同的分词器，按BM25返回最多50个候选。 */
    List<RecallHit> search(String text, SearchFilter filter, int limit);
    /** 从一个一致性读视图导出活文档，供后续对象存储快照生成复用。 */
    void visit(Consumer<SearchDocument> consumer);
    /** 流式创建独立索引并原子切换，来源失败保留旧视图；空快照也表示已初始化。 */
    void replaceAll(Consumer<Consumer<SearchDocument>> source);
}
