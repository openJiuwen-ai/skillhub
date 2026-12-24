package com.openjiuwen.distribution.search;

import com.openjiuwen.distribution.search.client.*;
import com.openjiuwen.distribution.search.config.SearchProperties;
import com.openjiuwen.distribution.search.model.*;
import com.openjiuwen.distribution.search.retrieval.RrfFusionService;
import com.openjiuwen.common.enums.*;
import com.openjiuwen.common.search.SearchFilter;
import io.milvus.v2.client.*;
import io.milvus.v2.service.collection.request.*;
import lombok.extern.slf4j.Slf4j;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.io.TempDir;
import java.nio.file.Path;
import java.util.*;
import static org.assertj.core.api.Assertions.*;

/** 真实服务测试：IDEA可直接运行，普通Maven测试按live标签排除，只清理本次新建的独立测试集合。 */
@Slf4j
@Tag("live")
class SearchLiveIntegrationTest {
    @TempDir Path directory;

    @Test @DisplayName("真实768维模型和Milvus2.5.13完成写入、强一致读取、过滤、召回、RRF及删除")
    void verifiesRealModelAndMilvus() {
        var properties = liveProperties(); String productionCollection = properties.getCollection();
        String temporary = "skillhub_retrieval_test_" + UUID.randomUUID().toString().replace("-", "");
        if (!temporary.matches("skillhub_retrieval_test_[a-f0-9]{32}")) throw new AssertionError("测试集合名不安全");
        var administration = new MilvusClientV2(ConnectConfig.builder().uri(properties.getMilvusUri()).dbName(properties.getMilvusDatabase())
                .username(properties.getMilvusUsername()).password(properties.getMilvusPassword()).connectTimeoutMs(10000).rpcDeadlineMs(15000).build());
        boolean owned = false;
        try {
            assertThat(administration.hasCollection(HasCollectionReq.builder().collectionName(temporary).build())).isFalse();
            properties.setCollection(temporary); properties.setLocalDirectory(directory.toString()); properties.setMilvusTimeout(java.time.Duration.ofSeconds(15));
            try (var vectorIndex = new MilvusIndexClient(properties); var bm25 = new LuceneBm25Index(properties, SearchTestData.mapper())) {
                owned = true; vectorIndex.ensureReady();
                var model = new HttpEmbeddingClient(properties, SearchTestData.mapper());
                var texts = List.of("数据库SQL审核助手，检查数据库查询语句风险", "销售合同助手，生成客户报价和销售合同", "私有数据库审核工具");
                var embeddings = model.embed(texts); assertThat(embeddings).hasSize(3);
                for (var vector : embeddings) {
                    assertThat(vector).hasSize(768); double norm = vector.stream().mapToDouble(v -> v * (double) v).sum();
                    assertThat(norm).isCloseTo(1, within(1e-5));
                }
                var docs = List.of(document("test_sql", texts.get(0), Visibility.PUBLIC, properties),
                        document("test_sales", texts.get(1), Visibility.PUBLIC, properties), document("test_private", texts.get(2), Visibility.PRIVATE, properties));
                var records = new ArrayList<VectorRecord>(); for (int i = 0; i < docs.size(); i++) records.add(new VectorRecord(docs.get(i), embeddings.get(i)));
                vectorIndex.upsert(records); bm25.upsert(docs);
                assertThat(vectorIndex.find(List.of("test_sql")).get("test_sql").embedding()).hasSize(768);
                var queryVector = model.embed(List.of("SQL 数据库审核")).get(0);
                var vectorHits = vectorIndex.search(queryVector, SearchFilter.publicMarket(), 50);
                var keywordHits = bm25.search("SQL 数据库审核", SearchFilter.publicMarket(), 50);
                assertThat(vectorHits).extracting(RecallHit::assetId).contains("test_sql").doesNotContain("test_private");
                assertThat(keywordHits).extracting(RecallHit::assetId).contains("test_sql").doesNotContain("test_private");
                var fused = new RrfFusionService().fuse(vectorHits, keywordHits, 60, .5);
                assertThat(fused.get(0).assetId()).isEqualTo("test_sql");
                assertThat(vectorIndex.search(queryVector, new SearchFilter(null, Visibility.PRIVATE, null), 50))
                        .extracting(RecallHit::assetId).containsExactly("test_private");
                vectorIndex.delete(List.of("test_sql")); bm25.delete(List.of("test_sql"));
                assertThat(vectorIndex.find(List.of("test_sql"))).isEmpty();
                log.info("live retrieval verified dimensions={} vectorHits={} bm25Hits={}", 768, vectorHits.size(), keywordHits.size());
            }
            // 只有显式要求时才初始化正式集合，集合已有数据或结构不符时客户端绝不会删除它。
            if ("true".equals(System.getenv("SKILLHUB_SEARCH_LIVE_INITIALIZE"))) {
                properties.setCollection(productionCollection);
                try (var production = new MilvusIndexClient(properties)) { production.ensureReady(); }
                log.info("configured retrieval collection initialized or verified dimensions={}", 768);
            }
        } finally {
            try {
                if (owned) administration.dropCollection(DropCollectionReq.builder().collectionName(temporary).build());
            } finally { administration.close(); }
        }
    }
    /** 与应用共用YAML、profile及环境覆盖规则，不打印实际密码。 */
    private SearchProperties liveProperties() {
        var props = SearchLiveTestConfiguration.load();
        assertThat(props.getMilvusPassword()).as("当前YAML或环境变量需配置Milvus密码").isNotBlank();
        assertThat(props.getDimensions()).as("当前部署使用768维模型").isEqualTo(768);
        return props;
    }
    /** 测试数据只包含通用业务描述，不读取已有资产包或私有信息。 */
    private SearchDocument document(String id, String text, Visibility visibility, SearchProperties properties) {
        return new SearchDocument(id, AssetType.SKILL, visibility, "test_category", "SQL,测试", "test_version",
                SearchDocument.sha256(text), properties.getEmbeddingModel(), text, System.currentTimeMillis());
    }
}
