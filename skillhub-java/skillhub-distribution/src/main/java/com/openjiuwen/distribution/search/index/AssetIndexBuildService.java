package com.openjiuwen.distribution.search.index;

import com.openjiuwen.distribution.search.client.*;
import com.openjiuwen.distribution.search.config.SearchProperties;
import com.openjiuwen.distribution.search.model.*;
import com.openjiuwen.common.error.*;
import com.openjiuwen.common.redis.*;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.dao.DataAccessException;
import org.springframework.stereotype.Service;
import java.util.*;

/** 资产索引构建编排；不写MySQL业务表，向量复用仍刷新标量，跨存储失败通过幂等重试补偿。 */
@Slf4j
@Service
@RequiredArgsConstructor
@ConditionalOnProperty(name = {"skillhub.search.enabled", "skillhub.storage.enabled"}, havingValue = "true")
public class AssetIndexBuildService {
    private final AssetIndexSource source;
    private final VectorIndexClient vectors;
    private final Bm25IndexClient bm25;
    private final EmbeddingClient embeddings;
    private final SearchProperties properties;
    private final IndexBuildLock locks;
    private final IndexSnapshotStore snapshots;
    private final RedisClient redis;

    /** 同步执行明确范围；响应只在双索引和不可变快照成功发布后返回，不把异步入队冒充构建成功。 */
    public IndexBuildResult rebuild(RebuildIndexRequest request) {
        if (request == null || !request.isScopeValid()) throw new BizException(CommonErrorCode.PARAM_INVALID);
        if (request.assetIds() != null && request.assetIds().stream().anyMatch(id -> id == null || !id.matches("[A-Za-z0-9_-]{1,50}"))) {
            throw new BizException(CommonErrorCode.PARAM_INVALID);
        }
        String buildId; long[] counts = new long[4];
        // 与节点热加载互斥，防止一个旧广播在本节点增量写入期间替换工作视图。
        try (var lease = locks.acquire()) {
            synchronized (snapshots) {
                lease.check();
                try (var session = snapshots.begin()) {
                    buildId = session.buildId();
                    vectors.ensureReady();
                    if ("full".equals(request.mode())) full(session, lease, counts);
                    else incremental(request.assetIds().stream().distinct().toList(), session, lease, counts);
                    lease.check(); String key = session.upload(lease);
                    if ("full".equals(request.mode())) { snapshots.invalidateLoaded(); session.installLocal(); }
                    lease.check(); redis.set(SearchRedisKeys.CURRENT, key, RedisTtl.THIRTY_DAYS);
                    snapshots.markLoaded(key);
                    // 广播丢失不回滚已发布快照；节点轮询同一持久指针补偿丢失通知。
                    try { redis.publish(SearchRedisKeys.RELOAD_TOPIC, key); }
                    catch (RuntimeException ex) { log.warn("index reload notification deferred type={}", ex.getClass().getSimpleName()); }
                }
            }
        } catch (DataAccessException ex) {
            log.warn("index build dependency unavailable type={}", ex.getClass().getSimpleName());
            throw new BizException(CommonErrorCode.SERVICE_UNAVAILABLE, "索引构建数据依赖暂时不可用");
        }
        log.info("asset index build completed buildId={} mode={} indexed={} embedded={} reused={} deleted={}",
                buildId, request.mode(), counts[0], counts[1], counts[2], counts[3]);
        return new IndexBuildResult(buildId, request.mode(), counts[0], counts[1], counts[2], counts[3], properties.getEmbeddingModel(), properties.getDimensions());
    }

    /** 游标遍历真实源，部分批次失败不发布不完整catalog；全部读取成功后才对账删除孤儿。 */
    private void full(IndexSnapshotStore.Session session, IndexBuildLock.Lease lease, long[] counts) {
        String cursor = null;
        while (true) {
            lease.check(); var ids = source.nextIds(cursor); if (ids.isEmpty()) break;
            if (ids.size() > 100 || cursor != null && ids.get(ids.size() - 1).compareTo(cursor) <= 0) {
                throw new BizException(CommonErrorCode.INTERNAL_ERROR, "索引源游标未前进");
            }
            session.append(build(ids, lease, counts)); cursor = ids.get(ids.size() - 1);
        }
        vectors.scanIds(ids -> {
            lease.check(); var eligible = source.eligibleIds(ids);
            var removed = ids.stream().filter(id -> !eligible.contains(id)).toList();
            vectors.delete(removed); counts[3] += removed.size();
        });
    }

    /** 增量必须基于完整快照，冷节点先加载当前catalog；首次构建显式要求full。 */
    private void incremental(List<String> ids, IndexSnapshotStore.Session session, IndexBuildLock.Lease lease, long[] counts) {
        String current = redis.get(SearchRedisKeys.CURRENT);
        if (current == null) throw new BizException(CommonErrorCode.SERVICE_UNAVAILABLE, "尚无完整索引快照，请先执行full重建");
        snapshots.reload(current);
        var records = build(ids, lease, counts); var present = records.stream().map(r -> r.document().assetId()).collect(java.util.stream.Collectors.toSet());
        var removed = ids.stream().filter(id -> !present.contains(id)).toList();
        lease.check(); vectors.delete(removed); snapshots.invalidateLoaded(); bm25.delete(removed); counts[3] += removed.size();
        bm25.upsert(records.stream().map(VectorRecord::document).toList());
        List<SearchDocument> batch = new ArrayList<>();
        bm25.visit(doc -> { batch.add(doc); if (batch.size() == 100) { export(batch, session, lease); batch.clear(); } });
        if (!batch.isEmpty()) export(batch, session, lease);
    }

    /** 只在最终文本指纹、模型及维度一致时复用向量，版本/标签/分类/可见性标量仍幂等upsert。 */
    private List<VectorRecord> build(List<String> ids, IndexBuildLock.Lease lease, long[] counts) {
        var documents = source.load(ids, lease::check); if (documents.isEmpty()) return List.of();
        var previous = vectors.find(documents.stream().map(SearchDocument::assetId).toList());
        Map<String, List<Float>> encoded = new HashMap<>(); List<SearchDocument> missing = new ArrayList<>();
        for (var doc : documents) {
            var old = previous.get(doc.assetId());
            if (old != null && doc.textHash().equals(old.textHash()) && doc.modelVersion().equals(old.modelVersion())
                    && old.embedding().size() == properties.getDimensions()) {
                encoded.put(doc.assetId(), old.embedding()); counts[2]++;
            } else missing.add(doc);
        }
        for (int start = 0; start < missing.size(); start += properties.getEmbeddingBatchSize()) {
            lease.check(); var batch = missing.subList(start, Math.min(missing.size(), start + properties.getEmbeddingBatchSize()));
            var values = embeddings.embed(batch.stream().map(SearchDocument::retrievalText).toList());
            if (values.size() != batch.size()) throw new BizException(CommonErrorCode.SERVICE_UNAVAILABLE, "向量模型返回数量不匹配");
            for (int i = 0; i < batch.size(); i++) encoded.put(batch.get(i).assetId(), values.get(i));
            counts[1] += batch.size();
        }
        var records = documents.stream().map(doc -> new VectorRecord(doc, encoded.get(doc.assetId()))).toList();
        lease.check(); vectors.upsert(records); counts[0] += records.size(); return records;
    }

    /** 导出完整本节点文本/向量快照；任何分支不一致时失败，避免发布只有部分向量的catalog。 */
    private void export(List<SearchDocument> documents, IndexSnapshotStore.Session session, IndexBuildLock.Lease lease) {
        lease.check(); var found = vectors.find(documents.stream().map(SearchDocument::assetId).toList());
        List<VectorRecord> records = new ArrayList<>();
        for (var doc : documents) {
            var vector = found.get(doc.assetId());
            if (vector == null || !doc.textHash().equals(vector.textHash()) || !doc.versionId().equals(vector.versionId())
                    || !doc.modelVersion().equals(vector.modelVersion())) {
                throw new BizException(CommonErrorCode.SERVICE_UNAVAILABLE, "双索引不一致，请执行full重建");
            }
            records.add(new VectorRecord(doc, vector.embedding()));
        }
        session.append(records);
    }
}
