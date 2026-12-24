package com.openjiuwen.distribution.search.index;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.openjiuwen.distribution.search.client.*;
import com.openjiuwen.distribution.search.config.SearchProperties;
import com.openjiuwen.distribution.search.model.*;
import com.openjiuwen.common.enums.*;
import com.openjiuwen.common.error.*;
import com.openjiuwen.common.redis.*;
import com.openjiuwen.common.search.SearchFilter;
import com.openjiuwen.common.storage.StorageService;
import com.openjiuwen.common.storage.StorageWriteScope;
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

/** 真实Lucene和对象快照贯通构建流程；数据库、embedding、Redis、Milvus边界使用替身，不访问用户资产。 */
class AssetIndexBuildServiceTest {
    @TempDir Path directory;
    private final AssetIndexSource source = mock(AssetIndexSource.class);
    private final VectorIndexClient vectors = mock(VectorIndexClient.class);
    private final EmbeddingClient embeddings = mock(EmbeddingClient.class);
    private final StorageService storage = mock(StorageService.class);
    private final RedisClient redis = mock(RedisClient.class);
    private final Map<String, SearchDocument> documents = new LinkedHashMap<>();
    private final Map<String, VectorRecord> indexed = new LinkedHashMap<>();
    private final Map<String, byte[]> objects = new HashMap<>();
    private final AtomicReference<String> pointer = new AtomicReference<>();
    private SearchProperties properties;
    private LuceneBm25Index bm25;
    private IndexSnapshotStore snapshots;
    private AssetIndexBuildService service;

    /** 搭建只在内存读写的边界，向量复用和正文hash仍由生产编排代码判断。 */
    @BeforeEach void setup() {
        properties = new SearchProperties(); properties.setDimensions(3); properties.setLocalDirectory(directory.toString());
        bm25 = new LuceneBm25Index(properties, new ObjectMapper()); snapshots = new IndexSnapshotStore(storage, properties, new ObjectMapper(), bm25);
        SimpleLock lock = new SimpleLock() {
            @Override public Optional<SimpleLock> extend(Duration most, Duration least) { return Optional.of(this); }
            @Override public void unlock() { }
        };
        service = new AssetIndexBuildService(source, vectors, bm25, embeddings, properties, new IndexBuildLock(config -> Optional.of(lock)), snapshots, redis);
        given(source.nextIds(null)).willAnswer(call -> List.copyOf(documents.keySet()));
        given(source.nextIds(argThat(Objects::nonNull))).willReturn(List.of());
        given(source.load(anyList(), any())).willAnswer(call -> {
            ((Runnable) call.getArgument(1)).run(); return ((List<String>) call.getArgument(0)).stream().map(documents::get).filter(Objects::nonNull).toList();
        });
        given(source.eligibleIds(anyList())).willAnswer(call -> new HashSet<>(documents.keySet()));
        given(vectors.find(anyList())).willAnswer(call -> {
            Map<String, StoredVector> found = new HashMap<>();
            for (String id : (List<String>) call.getArgument(0)) { var value = indexed.get(id); if (value != null) {
                var doc = value.document(); found.put(id, new StoredVector(id, doc.versionId(), doc.textHash(), doc.modelVersion(), value.embedding()));
            }} return found;
        });
        willAnswer(call -> { for (var record : (List<VectorRecord>) call.getArgument(0)) indexed.put(record.document().assetId(), record); return null; }).given(vectors).upsert(anyList());
        willAnswer(call -> { for (String id : (Collection<String>) call.getArgument(0)) indexed.remove(id); return null; }).given(vectors).delete(anyCollection());
        willAnswer(call -> { var ids = List.copyOf(indexed.keySet()); if (!ids.isEmpty()) ((java.util.function.Consumer<List<String>>) call.getArgument(0)).accept(ids); return null; }).given(vectors).scanIds(any());
        given(embeddings.embed(anyList())).willAnswer(call -> ((List<String>) call.getArgument(0)).stream().map(t -> List.of(1f, 0f, 0f)).toList());
        willAnswer(call -> { String key = ((StorageWriteScope.Target) call.getArgument(0)).claim(); if (objects.containsKey(key)) throw new AssertionError("快照不能覆盖");
            byte[] bytes = ((InputStream) call.getArgument(1)).readAllBytes(); assertThat((long) bytes.length).isEqualTo((Long) call.getArgument(2)); objects.put(key, bytes); return null;
        }).given(storage).uploadFresh(any(), any(), anyLong(), anyString(), anyMap());
        given(storage.open(anyString(), isNull())).willAnswer(call -> { byte[] bytes = objects.get(call.getArgument(0));
            if (bytes == null) throw new BizException(CommonErrorCode.NOT_FOUND); return new ByteArrayInputStream(bytes); });
        given(redis.get(SearchRedisKeys.CURRENT)).willAnswer(call -> pointer.get());
        willAnswer(call -> { pointer.set(call.getArgument(1)); return null; }).given(redis).set(eq(SearchRedisKeys.CURRENT), anyString(), any());
        documents.put("a", doc("a", "v1", Visibility.PUBLIC, "SQL 数据库审核助手"));
    }
    /** 释放真实Lucene文件句柄，临时目录由JUnit清理。 */
    @AfterEach void close() { bm25.close(); }
    /** 只使用白名单业务描述构造测试源，不读取私有配置。 */
    private SearchDocument doc(String id, String version, Visibility visibility, String text) {
        return new SearchDocument(id, AssetType.SKILL, visibility, "category", "SQL", version, SearchDocument.sha256(text), properties.getEmbeddingModel(), text, 1);
    }

    @Test @DisplayName("全量写入768配置以外的可配置测试向量、真实BM25和六组快照，重启可恢复")
    void fullBuildAndColdReload() {
        indexed.put("orphan", new VectorRecord(doc("orphan", "v0", Visibility.PUBLIC, "旧资产"), List.of(1f, 0f, 0f)));
        var result = service.rebuild(new RebuildIndexRequest("full", null));
        assertThat(result.indexed()).isEqualTo(1); assertThat(result.embedded()).isEqualTo(1); assertThat(result.deleted()).isEqualTo(1);
        assertThat(indexed).containsOnlyKeys("a"); assertThat(objects).hasSize(13);
        assertThat(objects.keySet()).allMatch(key -> key.contains("/" + result.buildId() + "/"));
        then(storage).should(never()).upload(anyString(), any(), anyLong(), anyString(), anyMap());
        assertThat(bm25.search("SQL", SearchFilter.publicMarket(), 50)).extracting(RecallHit::assetId).containsExactly("a");
        try (var cold = new LuceneBm25Index(properties, new ObjectMapper())) {
            assertThat(cold.isReady()).isFalse(); new IndexSnapshotStore(storage, properties, new ObjectMapper(), cold).reload(pointer.get());
            assertThat(cold.search("SQL", SearchFilter.publicMarket(), 50)).extracting(RecallHit::assetId).containsExactly("a");
        }
    }

    /** 重复全量构建使用不同随机范围，旧快照字节不变，旧路径不能获得新的普通PUT许可。 */
    @Test void repeatedBuildsNeverOverwritePublishedObjects() {
        var first = service.rebuild(new RebuildIndexRequest("full", null));
        var old = new HashMap<>(objects);
        var second = service.rebuild(new RebuildIndexRequest("full", null));
        assertThat(second.buildId()).isNotEqualTo(first.buildId());
        assertThat(objects).hasSize(26);
        old.forEach((key, bytes) -> assertThat(objects.get(key)).isEqualTo(bytes));
    }

    /** 快照上传中途失败不能发布catalog指针，旧BM25保持可用，下次构建重新分配范围。 */
    @Test void failedSnapshotUploadKeepsOldPointerAndRetryUsesFreshScope() {
        service.rebuild(new RebuildIndexRequest("full", null)); String old = pointer.get();
        var oldKeys = Set.copyOf(objects.keySet());
        var failedTarget = new AtomicReference<StorageWriteScope.Target>();
        willAnswer(call -> {
            StorageWriteScope.Target target = call.getArgument(0);
            failedTarget.set(target); target.claim(); throw new BizException(CommonErrorCode.SERVICE_UNAVAILABLE);
        }).willAnswer(call -> {
            StorageWriteScope.Target target = call.getArgument(0); String key = target.claim();
            assertThat(objects).doesNotContainKey(key);
            objects.put(key, ((InputStream) call.getArgument(1)).readAllBytes()); return null;
        }).given(storage).uploadFresh(any(), any(), anyLong(), anyString(), anyMap());
        assertThatThrownBy(() -> service.rebuild(new RebuildIndexRequest("full", null))).isInstanceOf(BizException.class);
        assertThat(pointer.get()).isEqualTo(old); assertThat(objects.keySet()).isEqualTo(oldKeys);
        assertThat(bm25.search("SQL", SearchFilter.publicMarket(), 50)).hasSize(1);
        assertThatThrownBy(() -> failedTarget.get().claim()).isInstanceOf(BizException.class);
        var retried = service.rebuild(new RebuildIndexRequest("full", null));
        assertThat(pointer.get()).contains(retried.buildId());
        assertThat(failedTarget.get().key()).doesNotContain(retried.buildId());
    }

    @Test @DisplayName("文本未变复用向量，但版本与可见性标量仍更新，重复增量幂等")
    void reusesVectorAndUpdatesScalars() {
        service.rebuild(new RebuildIndexRequest("full", null));
        documents.put("a", doc("a", "v2", Visibility.PRIVATE, "SQL 数据库审核助手"));
        var result = service.rebuild(new RebuildIndexRequest("incremental", List.of("a", "a")));
        assertThat(result.embedded()).isZero(); assertThat(result.reused()).isEqualTo(1);
        assertThat(indexed.get("a").document().versionId()).isEqualTo("v2");
        assertThat(indexed.get("a").document().visibility()).isEqualTo(Visibility.PRIVATE);
        assertThat(bm25.search("SQL", SearchFilter.publicMarket(), 50)).isEmpty();
        then(embeddings).should(times(1)).embed(anyList());
    }

    @Test @DisplayName("文本指纹变化重新生成向量，下架或删除后清除双索引")
    void changedTextAndRemoval() {
        service.rebuild(new RebuildIndexRequest("full", null)); documents.put("a", doc("a", "v2", Visibility.PUBLIC, "合同销售助手"));
        assertThat(service.rebuild(new RebuildIndexRequest("incremental", List.of("a"))).embedded()).isEqualTo(1);
        documents.clear(); assertThat(service.rebuild(new RebuildIndexRequest("incremental", List.of("a"))).deleted()).isEqualTo(1);
        assertThat(indexed).isEmpty(); assertThat(bm25.search("合同", SearchFilter.publicMarket(), 50)).isEmpty();
    }

    @Test @DisplayName("源包失败不发布快照或执行孤儿清理，旧BM25保持可用")
    void failedSourceKeepsPublishedSnapshot() {
        service.rebuild(new RebuildIndexRequest("full", null)); String old = pointer.get();
        willThrow(new BizException(CommonErrorCode.PACKAGE_STRUCTURE_INVALID)).given(source).load(anyList(), any());
        assertThatThrownBy(() -> service.rebuild(new RebuildIndexRequest("full", null))).isInstanceOf(BizException.class);
        assertThat(pointer.get()).isEqualTo(old); assertThat(bm25.search("SQL", SearchFilter.publicMarket(), 50)).hasSize(1);
        then(vectors).should(times(1)).scanIds(any());
    }

    @Test @DisplayName("首次增量明确要求全量基线，未初始化不会返回伪成功")
    void incrementalNeedsBaseline() {
        assertThatThrownBy(() -> service.rebuild(new RebuildIndexRequest("incremental", List.of("a")))).isInstanceOf(BizException.class)
                .hasMessageContaining("full"); then(embeddings).shouldHaveNoInteractions();
    }

    @Test @DisplayName("损坏快照保留旧节点视图，广播失败由指针轮询兜底")
    void corruptSnapshotAndLostBroadcast() {
        willThrow(new IllegalStateException("模拟广播失败")).given(redis).publish(anyString(), anyString());
        service.rebuild(new RebuildIndexRequest("full", null));
        String part = objects.keySet().stream().filter(k -> k.startsWith("index/skill/") && k.endsWith("ndjson")).findFirst().orElseThrow();
        objects.put(part, new byte[]{1});
        var reader = new IndexSnapshotStore(storage, properties, new ObjectMapper(), bm25);
        assertThatThrownBy(() -> reader.reload(pointer.get())).isInstanceOf(BizException.class);
        assertThat(bm25.search("SQL", SearchFilter.publicMarket(), 50)).hasSize(1);
    }

    @Test @DisplayName("空数据库生成已初始化的空快照，不保留历史孤儿")
    void emptyFullSnapshotIsValid() {
        documents.clear(); var result = service.rebuild(new RebuildIndexRequest("full", null));
        assertThat(result.indexed()).isZero(); assertThat(bm25.isReady()).isTrue();
        assertThat(bm25.search("SQL", SearchFilter.publicMarket(), 50)).isEmpty();
    }

    @Test @DisplayName("本地视图修改后Redis发布失败，旧指针仍能重新装载，不能复用错误的已加载标记")
    void failedPublicationCanRestorePublishedView() {
        service.rebuild(new RebuildIndexRequest("full", null)); String old = pointer.get();
        documents.put("a", doc("a", "v2", Visibility.PUBLIC, "合同销售助手"));
        willThrow(new org.springframework.dao.DataAccessResourceFailureException("模拟Redis发布故障")).given(redis).set(eq(SearchRedisKeys.CURRENT), anyString(), any());
        assertThatThrownBy(() -> service.rebuild(new RebuildIndexRequest("full", null))).isInstanceOf(BizException.class)
                .satisfies(error -> assertThat(((BizException) error).getCode()).isEqualTo(10009));
        assertThat(pointer.get()).isEqualTo(old); assertThat(snapshots.isLoaded(old)).isFalse();
        snapshots.reload(old); assertThat(bm25.search("SQL", SearchFilter.publicMarket(), 50)).hasSize(1);
    }

    @Test @DisplayName("同一节点的并发重建先尝试ShedLock，立即冲突而不是等待本地视图锁")
    void concurrentBuildRejectsImmediately() throws Exception {
        var held = new java.util.concurrent.atomic.AtomicBoolean();
        SimpleLock token = new SimpleLock() {
            @Override public Optional<SimpleLock> extend(Duration most, Duration least) { return Optional.of(this); }
            @Override public void unlock() { held.set(false); }
        };
        var concurrent = new AssetIndexBuildService(source, vectors, bm25, embeddings, properties,
                new IndexBuildLock(config -> held.compareAndSet(false, true) ? Optional.of(token) : Optional.empty()), snapshots, redis);
        var entered = new java.util.concurrent.CountDownLatch(1); var proceed = new java.util.concurrent.CountDownLatch(1);
        willAnswer(call -> { entered.countDown(); if (!proceed.await(10, java.util.concurrent.TimeUnit.SECONDS)) throw new AssertionError("测试超时");
            return List.copyOf(documents.values()); }).given(source).load(anyList(), any());
        var first = java.util.concurrent.CompletableFuture.supplyAsync(() -> concurrent.rebuild(new RebuildIndexRequest("full", null)));
        try {
            assertThat(entered.await(5, java.util.concurrent.TimeUnit.SECONDS)).isTrue();
            assertThatThrownBy(() -> concurrent.rebuild(new RebuildIndexRequest("full", null))).isInstanceOf(BizException.class).hasMessageContaining("正在运行");
        } finally { proceed.countDown(); }
        assertThat(first.get(10, java.util.concurrent.TimeUnit.SECONDS).indexed()).isEqualTo(1);
    }
}
