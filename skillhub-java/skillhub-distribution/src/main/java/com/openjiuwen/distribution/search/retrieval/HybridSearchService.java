package com.openjiuwen.distribution.search.retrieval;

import com.openjiuwen.distribution.search.client.*;
import com.openjiuwen.distribution.search.config.SearchProperties;
import com.openjiuwen.distribution.search.model.RecallHit;
import com.openjiuwen.common.error.*;
import com.openjiuwen.common.search.SearchQuery;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Service;
import java.time.Duration;
import java.util.*;
import java.util.concurrent.*;

/** 两路并行召回、共享总期限和RRF融合；候选结果仍是内部结果，不能绕过MySQL准入。 */
@Slf4j
@Service
@RequiredArgsConstructor
@ConditionalOnProperty(name = "skillhub.search.enabled", havingValue = "true")
public class HybridSearchService {
    private final EmbeddingClient embedding;
    private final VectorIndexClient vectors;
    private final Bm25IndexClient bm25;
    private final RetrievalSettingsService settings;
    private final RrfFusionService fusion;
    private final SearchQueryExecutor executor;
    private final SearchProperties properties;
    /** 一路故障保留另一路；双路故障明确要求上层使用LIKE，空匹配结果不触发扩大查询。 */
    public RecallResult recall(SearchQuery query) {
        Objects.requireNonNull(query); var options = settings.current();
        long deadline = System.nanoTime() + properties.getQueryTimeout().toNanos();
        Future<List<RecallHit>> vector = null, keyword = null;
        try {
            try {
                vector = executor.submit(() -> {
                    var remaining = Duration.ofNanos(Math.max(1, deadline - System.nanoTime()));
                    if (remaining.toMillis() < 1) throw new BizException(CommonErrorCode.SERVICE_UNAVAILABLE);
                    return vectors.search(embedding.embed(List.of(query.text()), remaining).get(0), query.filter(), 50);
                });
            } catch (RejectedExecutionException ex) { log.warn("vector recall executor saturated"); }
            try { keyword = executor.submit(() -> bm25.search(query.text(), query.filter(), 50)); }
            catch (RejectedExecutionException ex) { log.warn("BM25 recall executor saturated"); }
            var first = await(vector, deadline); var second = await(keyword, deadline);
            // 降级时可用通道独立排序，即使其正常权重配置为0，也不能丢弃唯一可用结果。
            double weight = first.failed() ? 1 : second.failed() ? 0 : options.bm25Weight();
            return new RecallResult(fusion.fuse(first.hits(), second.hits(), options.k(), weight), first.failed(), second.failed());
        } finally { executor.cancel(vector); executor.cancel(keyword); }
    }
    /** 每个Future使用剩余期限，两次等待不会把总期限翻倍。 */
    private Branch await(Future<List<RecallHit>> future, long deadline) {
        if (future == null) return new Branch(List.of(), true);
        try {
            var result = future.get(Math.max(1, deadline - System.nanoTime()), TimeUnit.NANOSECONDS);
            return new Branch(List.copyOf(result), false);
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt(); throw new BizException(CommonErrorCode.SERVICE_UNAVAILABLE, "检索请求已中断");
        } catch (ExecutionException | TimeoutException | CancellationException ex) {
            log.warn("recall branch unavailable type={}", ex.getClass().getSimpleName()); return new Branch(List.of(), true);
        }
    }
    /** 内部候选及降级信号，权限过滤由统一门面执行。 */
    public record RecallResult(List<RecallHit> hits, boolean vectorFailed, boolean bm25Failed) {
        public RecallResult { hits = List.copyOf(hits); }
        /** 单路失效也应向业务调用方显示降级。 */
        public boolean degraded() { return vectorFailed || bm25Failed; }
        /** 两路均失败才启动数据库LIKE。 */
        public boolean fallbackRequired() { return vectorFailed && bm25Failed; }
    }
    /** 单次有界等待的内部结果。 */
    private record Branch(List<RecallHit> hits, boolean failed) { }
}
