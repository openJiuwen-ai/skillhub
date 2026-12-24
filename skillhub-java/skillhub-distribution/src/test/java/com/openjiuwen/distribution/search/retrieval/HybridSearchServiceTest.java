package com.openjiuwen.distribution.search.retrieval;

import com.openjiuwen.distribution.search.SearchTestData;
import com.openjiuwen.distribution.search.client.*;
import com.openjiuwen.distribution.search.model.RecallHit;
import com.openjiuwen.common.search.*;
import com.openjiuwen.common.trace.TraceTaskDecorator;
import org.junit.jupiter.api.*;
import java.time.Duration;
import java.util.*;
import java.util.concurrent.*;
import static org.assertj.core.api.Assertions.*;
import static org.mockito.BDDMockito.*;

/** 真正并行任务验证单路降级、双路失败、共同期限和冷节点行为。 */
class HybridSearchServiceTest {
    private final EmbeddingClient embedding = mock(EmbeddingClient.class);
    private final VectorIndexClient vectors = mock(VectorIndexClient.class);
    private final Bm25IndexClient bm25 = mock(Bm25IndexClient.class);
    private final RetrievalSettingsService settings = mock(RetrievalSettingsService.class);
    private SearchQueryExecutor executor;
    private HybridSearchService service;
    @BeforeEach void setup() {
        var props = SearchTestData.properties(); props.setQueryTimeout(Duration.ofMillis(150));
        executor = new SearchQueryExecutor(props, new TraceTaskDecorator());
        service = new HybridSearchService(embedding, vectors, bm25, settings, new RrfFusionService(), executor, props);
        given(settings.current()).willReturn(new RetrievalSettingsService.Settings(60, .5));
    }
    @AfterEach void close() { executor.close(); }
    @Test @DisplayName("embedding失败仍返回关键词候选，标记降级")
    void fallsBackToKeywords() {
        given(embedding.embed(anyList(), any())).willThrow(new IllegalStateException());
        given(bm25.search(eq("SQL"), any(), eq(50))).willReturn(List.of(new RecallHit("a1", 2)));
        var result = service.recall(new SearchQuery("SQL", null));
        assertThat(result.degraded()).isTrue(); assertThat(result.fallbackRequired()).isFalse();
        assertThat(result.hits()).extracting(RecallHit::assetId).containsExactly("a1");
    }
    @Test @DisplayName("单路故障时可用通道独立排序，正常权重0也不能丢失唯一可用结果")
    void reweightsSurvivingBranch() {
        given(settings.current()).willReturn(new RetrievalSettingsService.Settings(60, 0));
        given(embedding.embed(anyList(), any())).willThrow(new IllegalStateException());
        given(bm25.search(anyString(), any(), eq(50))).willReturn(List.of(new RecallHit("a1", 2)));
        var result = service.recall(new SearchQuery("SQL", null));
        assertThat(result.hits()).extracting(RecallHit::assetId).containsExactly("a1");
        assertThat(result.hits().get(0).score()).isCloseTo(1.0 / 61, within(1e-12));
    }
    @Test @DisplayName("正常空结果不触发LIKE，两路均失败明确触发兜底")
    void separatesNoMatchFromFailure() {
        given(embedding.embed(anyList(), any())).willReturn(List.of(List.of(1f, 0f))); given(vectors.search(anyList(), any(), eq(50))).willReturn(List.of());
        given(bm25.search(anyString(), any(), eq(50))).willReturn(List.of());
        assertThat(service.recall(new SearchQuery("SQL", null)).fallbackRequired()).isFalse();
        given(vectors.search(anyList(), any(), eq(50))).willThrow(new IllegalStateException());
        given(bm25.search(anyString(), any(), eq(50))).willThrow(new IllegalStateException());
        assertThat(service.recall(new SearchQuery("SQL", null)).fallbackRequired()).isTrue();
    }
    @Test @DisplayName("两路确实并行且共享期限，慢向量不会阻止读取已完成BM25")
    void runsBranchesConcurrentlyWithBoundedWait() {
        var keywordStarted = new CountDownLatch(1);
        given(embedding.embed(anyList(), any())).willAnswer(call -> {
            if (!keywordStarted.await(1, TimeUnit.SECONDS)) throw new AssertionError("关键词未并行启动");
            Thread.sleep(2000); return List.of(List.of(1f, 0f));
        });
        given(bm25.search(anyString(), any(), eq(50))).willAnswer(call -> { keywordStarted.countDown(); return List.of(new RecallHit("a1", 1)); });
        Assertions.assertTimeoutPreemptively(Duration.ofSeconds(1), () -> {
            var result = service.recall(new SearchQuery("SQL", null)); assertThat(result.vectorFailed()).isTrue();
            assertThat(result.hits()).extracting(RecallHit::assetId).containsExactly("a1");
        });
    }
}
