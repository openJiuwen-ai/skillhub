package com.openjiuwen.distribution.search.client;

import com.openjiuwen.distribution.search.model.*;
import com.openjiuwen.common.search.SearchFilter;
import java.util.*;
import java.util.function.Consumer;

/** 向量索引公共能力，不负责选择有效版本、写业务表或决定访问权限。 */
public interface VectorIndexClient {
    /** 延迟连接并验证或初始化集合/HNSW索引，结构不符时拒绝而非删除重建。 */
    void ensureReady();
    /** 批量获取复用判据，最多100个ID。 */
    Map<String, StoredVector> find(List<String> assetIds);
    /** 按资产ID幂等更新向量和所有标量，最多100条。 */
    void upsert(List<VectorRecord> records);
    /** 幂等删除不再参与召回的资产。 */
    void delete(Collection<String> assetIds);
    /** 按类型、可见性、分类及当前模型召回最多50项。 */
    List<RecallHit> search(List<Float> embedding, SearchFilter filter, int limit);
    /** 游标批量遍历ID，供后续全量对账复用，不把全部索引载入内存。 */
    void scanIds(Consumer<List<String>> consumer);
}
