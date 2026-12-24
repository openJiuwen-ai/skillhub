package com.openjiuwen.distribution.search.client;

import com.google.gson.*;
import com.openjiuwen.distribution.search.config.SearchProperties;
import com.openjiuwen.distribution.search.model.*;
import com.openjiuwen.common.error.*;
import com.openjiuwen.common.search.SearchFilter;
import io.milvus.v2.client.*;
import io.milvus.v2.common.*;
import io.milvus.v2.service.collection.request.*;
import io.milvus.v2.service.index.request.*;
import io.milvus.v2.service.vector.request.*;
import io.milvus.v2.service.vector.request.data.FloatVec;
import jakarta.annotation.PreDestroy;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Component;
import java.util.*;
import java.util.function.*;

/** Milvus SDK适配，当前部署为2.5.13；默认集合768维，写入固定十字段，检索只输出ID及分数。 */
@Slf4j
@Component
@ConditionalOnProperty(name = "skillhub.search.enabled", havingValue = "true")
public class MilvusIndexClient implements VectorIndexClient, AutoCloseable {
    private static final String VECTOR = "embedding", INDEX = "embedding_hnsw";
    private static final Map<String, Integer> LENGTHS = Map.of("asset_id", 50, "asset_type", 32, "visibility", 16,
            "category_id", 50, "tags", 1024, "version_id", 50, "text_hash", 64, "model_version", 64);
    private final SearchProperties properties;
    private final Supplier<MilvusClientV2> factory;
    private final Gson gson = new Gson();
    private volatile MilvusClientV2 client;
    private volatile boolean ready;
    /** 连接延迟建立，密码通过环境绑定属性传入，不使用MinIO凭据。 */
    @Autowired
    public MilvusIndexClient(SearchProperties properties) {
        this(properties, () -> new MilvusClientV2(ConnectConfig.builder().uri(properties.getMilvusUri())
                .username(properties.getMilvusUsername()).password(properties.getMilvusPassword()).dbName(properties.getMilvusDatabase())
                .connectTimeoutMs(properties.getMilvusTimeout().toMillis()).rpcDeadlineMs(properties.getMilvusTimeout().toMillis()).build()));
    }
    /** SDK工厂用于协议单元测试，不修改生产调用路径。 */
    MilvusIndexClient(SearchProperties properties, Supplier<MilvusClientV2> factory) { this.properties = properties; this.factory = factory; }

    /** 首次使用检查数据库中的集合，遇到已有不匹配结构明确失败。 */
    @Override public synchronized void ensureReady() {
        if (ready) return;
        try {
            if (client == null) client = factory.get();
            String collection = properties.getCollection();
            if (!client.hasCollection(HasCollectionReq.builder().collectionName(collection).build())) {
                try { client.createCollection(collectionRequest()); }
                catch (RuntimeException ex) {
                    if (!client.hasCollection(HasCollectionReq.builder().collectionName(collection).build())) throw ex;
                }
            }
            var description = client.describeCollection(DescribeCollectionReq.builder().collectionName(collection).build());
            var schema = description.getCollectionSchema();
            if (schema == null || !"asset_id".equals(description.getPrimaryFieldName())) throw mismatch();
            for (var entry : LENGTHS.entrySet()) {
                var field = schema.getField(entry.getKey());
                if (field == null || field.getDataType() != DataType.VarChar || field.getMaxLength() == null
                        || field.getMaxLength() < entry.getValue()) throw mismatch();
            }
            if (Boolean.TRUE.equals(schema.getField("asset_id").getAutoID())) throw mismatch();
            var vector = schema.getField(VECTOR);
            if (vector == null || vector.getDataType() != DataType.FloatVector || !Objects.equals(vector.getDimension(), properties.getDimensions())
                    || !Boolean.TRUE.equals(schema.getField("asset_type").getIsPartitionKey())
                    || schema.getField("updated_at") == null || schema.getField("updated_at").getDataType() != DataType.Int64) throw mismatch();
            if (!client.listIndexes(ListIndexesReq.builder().collectionName(collection).build()).contains(INDEX)) {
                client.createIndex(CreateIndexReq.builder().collectionName(collection).indexParams(List.of(index())).build());
            }
            var actual = client.describeIndex(DescribeIndexReq.builder().collectionName(collection).indexName(INDEX).build()).getIndexDescByIndexName(INDEX);
            if (actual == null || actual.getIndexType() != IndexParam.IndexType.HNSW || actual.getMetricType() != IndexParam.MetricType.COSINE
                    || !VECTOR.equals(actual.getFieldName()) || actual.getExtraParams() == null
                    || !"16".equals(actual.getExtraParams().get("M")) || !"200".equals(actual.getExtraParams().get("efConstruction"))) throw mismatch();
            client.loadCollection(LoadCollectionReq.builder().collectionName(collection).build()); ready = true;
        } catch (BizException ex) { throw ex; }
        catch (RuntimeException ex) { throw failure(ex); }
    }
    /** 资产类型作为分区键，Milvus集合与MySQL表相互独立。 */
    private CreateCollectionReq collectionRequest() {
        var schema = MilvusClientV2.CreateSchema();
        for (var entry : LENGTHS.entrySet()) schema.addField(AddFieldReq.builder().fieldName(entry.getKey()).dataType(DataType.VarChar)
                .maxLength(entry.getValue()).isPrimaryKey("asset_id".equals(entry.getKey())).autoID(false)
                .isPartitionKey("asset_type".equals(entry.getKey())).build());
        schema.addField(AddFieldReq.builder().fieldName(VECTOR).dataType(DataType.FloatVector).dimension(properties.getDimensions()).build());
        schema.addField(AddFieldReq.builder().fieldName("updated_at").dataType(DataType.Int64).build());
        return CreateCollectionReq.builder().collectionName(properties.getCollection()).collectionSchema(schema).numPartitions(16)
                .indexParams(List.of(index())).build();
    }
    /** 设计固定的HNSW/COSINE参数，不把原始分数与BM25分数直接相加。 */
    private IndexParam index() {
        return IndexParam.builder().fieldName(VECTOR).indexName(INDEX).indexType(IndexParam.IndexType.HNSW)
                .metricType(IndexParam.MetricType.COSINE).extraParams(Map.of("M", 16, "efConstruction", 200)).build();
    }
    /** 返回当前向量的版本、摘要和模型，供构建端复用，不代表当前访问者有权下载。 */
    @Override public Map<String, StoredVector> find(List<String> assetIds) {
        ids(assetIds); if (assetIds.isEmpty()) return Map.of(); ensureReady();
        try {
            var response = client.query(QueryReq.builder().collectionName(properties.getCollection()).filter("asset_id in " + gson.toJson(assetIds))
                    .outputFields(List.of("asset_id", "version_id", "text_hash", "model_version", VECTOR)).consistencyLevel(ConsistencyLevel.STRONG).build());
            Map<String, StoredVector> result = new HashMap<>();
            for (var row : response.getQueryResults()) {
                var entity = row.getEntity(); String id = Objects.toString(entity.get("asset_id"), "");
                if (!assetIds.contains(id) || !(entity.get(VECTOR) instanceof List<?> values)) throw unavailable();
                List<Number> vector = new ArrayList<>();
                for (var value : values) { if (!(value instanceof Number number)) throw unavailable(); vector.add(number); }
                result.put(id, new StoredVector(id, Objects.toString(entity.get("version_id"), ""), Objects.toString(entity.get("text_hash"), ""),
                        Objects.toString(entity.get("model_version"), ""), VectorNormalizer.normalize(vector, properties.getDimensions())));
            }
            return Map.copyOf(result);
        } catch (BizException ex) { throw ex; }
        catch (RuntimeException ex) { throw failure(ex); }
    }
    /** 向量复用时也执行upsert，确保version_id、visibility及分类标量全部刷新。 */
    @Override public void upsert(List<VectorRecord> records) {
        if (records == null || records.size() > 100) throw new BizException(CommonErrorCode.PARAM_INVALID);
        if (records.isEmpty()) return;
        var rows = new ArrayList<JsonObject>();
        for (var record : records) {
            var doc = record.document(); var row = new JsonObject();
            if (!properties.getEmbeddingModel().equals(doc.modelVersion())) throw new BizException(CommonErrorCode.PARAM_INVALID, "文档模型与客户端配置不一致");
            row.addProperty("asset_id", doc.assetId()); row.addProperty("asset_type", doc.assetType().getCode());
            row.addProperty("visibility", doc.visibility().getCode()); row.addProperty("category_id", doc.categoryId()); row.addProperty("tags", doc.tags());
            row.addProperty("version_id", doc.versionId()); row.addProperty("text_hash", doc.textHash()); row.addProperty("model_version", doc.modelVersion());
            row.addProperty("updated_at", doc.updatedAt()); row.add(VECTOR, gson.toJsonTree(VectorNormalizer.normalize(record.embedding(), properties.getDimensions())));
            rows.add(row);
        }
        ensureReady();
        try { client.upsert(UpsertReq.builder().collectionName(properties.getCollection()).data(rows).build()); }
        catch (RuntimeException ex) { throw failure(ex); }
    }
    /** 按ID幂等删除，不接受调用方拼接的过滤表达式。 */
    @Override public void delete(Collection<String> assetIds) {
        ids(assetIds); if (assetIds.isEmpty()) return; ensureReady();
        try { client.delete(DeleteReq.builder().collectionName(properties.getCollection()).ids(new ArrayList<>(assetIds)).build()); }
        catch (RuntimeException ex) { throw failure(ex); }
    }
    /** 用户筛选值按JSON字符串转义，查询ef=64，最终状态与授权由MySQL核验。 */
    @Override public List<RecallHit> search(List<Float> embedding, SearchFilter filter, int limit) {
        if (filter == null || limit < 1 || limit > 50) throw new BizException(CommonErrorCode.PARAM_INVALID);
        var normalized = VectorNormalizer.normalize(embedding, properties.getDimensions()); ensureReady();
        var clauses = new ArrayList<String>(); clauses.add("model_version == " + gson.toJson(properties.getEmbeddingModel()));
        if (filter.assetType() != null) clauses.add("asset_type == " + gson.toJson(filter.assetType().getCode()));
        if (filter.visibility() != null) clauses.add("visibility == " + gson.toJson(filter.visibility().getCode()));
        if (filter.categoryId() != null) clauses.add("category_id == " + gson.toJson(filter.categoryId()));
        try {
            var response = client.search(SearchReq.builder().collectionName(properties.getCollection()).annsField(VECTOR)
                    .data(List.of(new FloatVec(normalized))).filter(String.join(" and ", clauses)).topK(limit)
                    .searchParams(Map.of("ef", 64)).consistencyLevel(ConsistencyLevel.STRONG).build());
            if (response.getSearchResults().isEmpty()) return List.of();
            return response.getSearchResults().get(0).stream().map(hit -> new RecallHit(Objects.toString(hit.getId()), hit.getScore())).toList();
        } catch (BizException ex) { throw ex; }
        catch (RuntimeException ex) { throw failure(ex); }
    }
    /** SDK游标读批次，回调异常向上传播，数据库读取失败不能当作空索引。 */
    @Override public void scanIds(Consumer<List<String>> consumer) {
        Objects.requireNonNull(consumer); ensureReady();
        io.milvus.orm.iterator.QueryIterator iterator;
        try { iterator = client.queryIterator(QueryIteratorReq.builder().collectionName(properties.getCollection()).expr("")
                .outputFields(List.of("asset_id")).batchSize(100).limit(-1).consistencyLevel(ConsistencyLevel.STRONG).build()); }
        catch (RuntimeException ex) { throw failure(ex); }
        try {
            while (true) {
                List<String> batch;
                try {
                    var rows = iterator.next(); if (rows.isEmpty()) break;
                    batch = rows.stream().map(row -> Objects.toString(row.getFieldValues().get("asset_id"))).toList();
                } catch (RuntimeException ex) { throw failure(ex); }
                consumer.accept(batch);
            }
        } finally {
            try { iterator.close(); } catch (RuntimeException ex) { log.warn("Milvus iterator close failed type={}", ex.getClass().getSimpleName()); }
        }
    }
    /** 所有ID操作共享批量和字符限制。 */
    private void ids(Collection<String> values) {
        if (values == null || values.size() > 100 || values.stream().anyMatch(id -> id == null || !id.matches("[A-Za-z0-9_-]{1,50}"))) {
            throw new BizException(CommonErrorCode.PARAM_INVALID, "资产ID或批量大小不合法");
        }
    }
    /** 保留已有数据，要求使用正确维度/结构集合显式重建。 */
    private BizException mismatch() { return new BizException(CommonErrorCode.SERVICE_UNAVAILABLE, "Milvus集合维度或HNSW结构不匹配，请核对配置后全量重建"); }
    /** 网络及SDK异常只记录类型。 */
    private BizException failure(RuntimeException ex) { ready = false; log.warn("Milvus call unavailable type={}", ex.getClass().getSimpleName()); return unavailable(); }
    /** 依赖错误使用公共503。 */
    private BizException unavailable() { return new BizException(CommonErrorCode.SERVICE_UNAVAILABLE, "向量索引暂时不可用"); }
    /** 应用关闭释放gRPC通道。 */
    @Override @PreDestroy public void close() { if (client != null) client.close(); }
}
