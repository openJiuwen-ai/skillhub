package com.openjiuwen.distribution.search.index;

import com.openjiuwen.distribution.search.SearchLiveTestConfiguration;
import com.openjiuwen.distribution.search.SearchTestData;
import com.openjiuwen.distribution.search.client.*;
import com.openjiuwen.distribution.search.model.*;
import com.openjiuwen.common.enums.*;
import com.openjiuwen.common.redis.*;
import com.openjiuwen.common.search.SearchFilter;
import com.openjiuwen.common.storage.StorageService;
import com.openjiuwen.common.storage.StorageWriteScope;
import io.milvus.v2.client.*;
import io.milvus.v2.service.collection.request.*;
import net.javacrumbs.shedlock.core.SimpleLock;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.io.TempDir;
import java.io.*;
import java.nio.file.Path;
import java.time.Duration;
import java.util.*;
import java.util.concurrent.atomic.AtomicReference;
import static org.assertj.core.api.Assertions.*;
import static org.mockito.BDDMockito.*;

/** 真实模型/Milvus/本地BM25贯通构建；业务DB、Redis和快照存储隔离，绝不发布到正式catalog或修改现有资产。 */
@Tag("live")
class AssetIndexBuildLiveIntegrationTest {
    @TempDir Path directory;
    @Test @DisplayName("YAML配置的768维真实服务完成全量、向量复用、标量更新及删除")
    void buildsAgainstRealModelAndMilvus() {
        var properties = SearchLiveTestConfiguration.load();
        String collection = "skillhub_index_test_" + UUID.randomUUID().toString().replace("-", "");
        properties.setCollection(collection); properties.setLocalDirectory(directory.toString()); properties.setMilvusTimeout(Duration.ofSeconds(15));
        var admin = new MilvusClientV2(ConnectConfig.builder().uri(properties.getMilvusUri()).dbName(properties.getMilvusDatabase())
                .username(properties.getMilvusUsername()).password(properties.getMilvusPassword()).connectTimeoutMs(10000).rpcDeadlineMs(15000).build());
        boolean owned = false;
        try {
            assertThat(admin.hasCollection(HasCollectionReq.builder().collectionName(collection).build())).isFalse(); owned = true;
            try (var vectors = new MilvusIndexClient(properties); var bm25 = new LuceneBm25Index(properties, SearchTestData.mapper())) {
                var source = mock(AssetIndexSource.class); var storage = mock(StorageService.class); var redis = mock(RedisClient.class);
                var model = new HttpEmbeddingClient(properties, SearchTestData.mapper()); var current = new AtomicReference<String>();
                Map<String, byte[]> objects = new HashMap<>(); String id = "index_test_a"; String text = "数据库SQL审核助手，检查查询语句风险";
                var doc = new AtomicReference<>(new SearchDocument(id, AssetType.SKILL, Visibility.PUBLIC, "test", "SQL", "v1",
                        SearchDocument.sha256(text), properties.getEmbeddingModel(), text, System.currentTimeMillis()));
                given(source.nextIds(null)).willReturn(List.of(id)); given(source.nextIds(id)).willReturn(List.of());
                given(source.load(anyList(), any())).willAnswer(call -> doc.get() == null ? List.of() : List.of(doc.get()));
                given(source.eligibleIds(anyList())).willReturn(Set.of(id));
                given(redis.get(SearchRedisKeys.CURRENT)).willAnswer(call -> current.get());
                willAnswer(call -> { current.set(call.getArgument(1)); return null; }).given(redis).set(eq(SearchRedisKeys.CURRENT), anyString(), any());
                willAnswer(call -> { String key = ((StorageWriteScope.Target) call.getArgument(0)).claim();
                    assertThat(objects).doesNotContainKey(key); objects.put(key, ((InputStream) call.getArgument(1)).readAllBytes()); return null; })
                        .given(storage).uploadFresh(any(), any(), anyLong(), anyString(), anyMap());
                given(storage.open(anyString(), isNull())).willAnswer(call -> new ByteArrayInputStream(objects.get(call.getArgument(0))));
                SimpleLock held = new SimpleLock() {
                    @Override public void unlock() { }
                    @Override public Optional<SimpleLock> extend(Duration most, Duration least) { return Optional.of(this); }
                };
                var snapshots = new IndexSnapshotStore(storage, properties, SearchTestData.mapper(), bm25);
                var builds = new AssetIndexBuildService(source, vectors, bm25, model, properties,
                        new IndexBuildLock(config -> Optional.of(held)), snapshots, redis);
                var full = builds.rebuild(new RebuildIndexRequest("full", null));
                assertThat(full.embedded()).isEqualTo(1); assertThat(full.dimensions()).isEqualTo(768);
                assertThat(vectors.find(List.of(id)).get(id).embedding()).hasSize(768);
                assertThat(bm25.search("SQL", SearchFilter.publicMarket(), 50)).extracting(RecallHit::assetId).contains(id);
                doc.set(new SearchDocument(id, AssetType.SKILL, Visibility.PRIVATE, "changed", "SQL", "v2",
                        SearchDocument.sha256(text), properties.getEmbeddingModel(), text, System.currentTimeMillis()));
                var incremental = builds.rebuild(new RebuildIndexRequest("incremental", List.of(id)));
                assertThat(incremental.embedded()).isZero(); assertThat(incremental.reused()).isEqualTo(1);
                assertThat(vectors.find(List.of(id)).get(id).versionId()).isEqualTo("v2");
                var vector = model.embed(List.of("SQL数据库审核")).get(0);
                assertThat(vectors.search(vector, SearchFilter.publicMarket(), 50)).isEmpty();
                assertThat(vectors.search(vector, new SearchFilter(null, Visibility.PRIVATE, "changed"), 50))
                        .extracting(RecallHit::assetId).containsExactly(id);
                doc.set(null); assertThat(builds.rebuild(new RebuildIndexRequest("incremental", List.of(id))).deleted()).isEqualTo(1);
                assertThat(vectors.find(List.of(id))).isEmpty();
            }
        } finally {
            try { if (owned && collection.matches("skillhub_index_test_[a-f0-9]{32}")) admin.dropCollection(DropCollectionReq.builder().collectionName(collection).build()); }
            finally { admin.close(); }
        }
    }
}
