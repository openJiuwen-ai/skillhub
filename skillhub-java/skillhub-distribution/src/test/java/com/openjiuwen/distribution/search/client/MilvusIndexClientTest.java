package com.openjiuwen.distribution.search.client;

import com.openjiuwen.distribution.search.SearchTestData;
import com.openjiuwen.distribution.search.model.*;
import com.openjiuwen.common.enums.Visibility;
import com.openjiuwen.common.error.BizException;
import com.openjiuwen.common.search.SearchFilter;
import io.milvus.v2.client.MilvusClientV2;
import io.milvus.v2.common.*;
import io.milvus.v2.service.collection.request.*;
import io.milvus.v2.service.collection.response.DescribeCollectionResp;
import io.milvus.v2.service.index.response.DescribeIndexResp;
import io.milvus.v2.service.vector.request.*;
import io.milvus.v2.service.vector.response.*;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.*;
import org.mockito.junit.jupiter.MockitoExtension;
import java.util.*;
import static org.assertj.core.api.Assertions.*;
import static org.mockito.BDDMockito.*;

/** 捕获真正SDK请求验证Schema、HNSW及表达式转义，默认不连接真实Milvus。 */
@ExtendWith(MockitoExtension.class)
class MilvusIndexClientTest {
    @Mock MilvusClientV2 sdk;
    private MilvusIndexClient client;
    @BeforeEach void setup() { client = new MilvusIndexClient(SearchTestData.properties(), () -> sdk); }
    /** 用真实SDK值对象模拟服务端返回结构。 */
    private void ready(boolean exists, int dimensions) {
        given(sdk.hasCollection(any())).willReturn(exists);
        var schema = MilvusClientV2.CreateSchema();
        schema.addField(AddFieldReq.builder().fieldName("asset_id").dataType(DataType.VarChar).maxLength(50).isPrimaryKey(true).build());
        schema.addField(AddFieldReq.builder().fieldName("asset_type").dataType(DataType.VarChar).maxLength(32).isPartitionKey(true).build());
        for (var field : Map.of("visibility", 16, "category_id", 50, "tags", 1024, "version_id", 50, "text_hash", 64, "model_version", 64).entrySet()) {
            schema.addField(AddFieldReq.builder().fieldName(field.getKey()).dataType(DataType.VarChar).maxLength(field.getValue()).build());
        }
        schema.addField(AddFieldReq.builder().fieldName("updated_at").dataType(DataType.Int64).build());
        schema.addField(AddFieldReq.builder().fieldName("embedding").dataType(DataType.FloatVector).dimension(dimensions).build());
        given(sdk.describeCollection(any())).willReturn(DescribeCollectionResp.builder().primaryFieldName("asset_id").collectionSchema(schema).build());
        if (dimensions == 2) {
            given(sdk.listIndexes(any())).willReturn(List.of("embedding_hnsw"));
            given(sdk.describeIndex(any())).willReturn(DescribeIndexResp.builder().indexDescriptions(List.of(
                    DescribeIndexResp.IndexDesc.builder().indexName("embedding_hnsw").fieldName("embedding")
                            .indexType(IndexParam.IndexType.HNSW).metricType(IndexParam.MetricType.COSINE)
                            .extraParams(Map.of("M", "16", "efConstruction", "200")).build())).build());
        }
    }
    @Test @DisplayName("首次创建十字段集合、分区键、HNSW参数符合设计")
    void createsDocumentedSchema() {
        ready(false, 2); client.ensureReady(); var request = ArgumentCaptor.forClass(CreateCollectionReq.class);
        then(sdk).should().createCollection(request.capture()); var value = request.getValue();
        assertThat(value.getCollectionSchema().getFieldSchemaList()).hasSize(10);
        assertThat(value.getCollectionSchema().getField("asset_type").getIsPartitionKey()).isTrue();
        assertThat(value.getIndexParams().get(0).getMetricType()).isEqualTo(IndexParam.MetricType.COSINE);
        assertThat(value.getIndexParams().get(0).getExtraParams()).containsEntry("M", 16).containsEntry("efConstruction", 200);
    }
    @Test @DisplayName("已有不匹配维度拒绝，禁止删除或覆盖集合")
    void refusesWrongDimension() {
        ready(true, 3); assertThatThrownBy(client::ensureReady).isInstanceOf(BizException.class).hasMessageContaining("维度");
        then(sdk).should(never()).createCollection(any()); then(sdk).should(never()).dropCollection(any());
    }
    @Test @DisplayName("复用向量仍更新新版本及私有标量，不将正文写Milvus")
    void refreshesMetadata() {
        ready(true, 2);
        client.upsert(List.of(new VectorRecord(SearchTestData.document("a1", "database", Visibility.PRIVATE, "v2"), List.of(3f, 4f))));
        var request = ArgumentCaptor.forClass(UpsertReq.class); then(sdk).should().upsert(request.capture()); var row = request.getValue().getData().get(0);
        assertThat(row.get("version_id").getAsString()).isEqualTo("v2"); assertThat(row.get("visibility").getAsString()).isEqualTo("private");
        assertThat(row.entrySet()).hasSize(10); assertThat(row.has("retrieval_text")).isFalse();
        assertThat(row.getAsJsonArray("embedding").get(0).getAsFloat()).isEqualTo(.6f);
    }
    @Test @DisplayName("查询ef64且始终限定模型，分类值JSON转义防注入")
    void escapesFilters() {
        ready(true, 2); given(sdk.search(any())).willReturn(SearchResp.builder().searchResults(List.of()).build());
        client.search(List.of(1f, 0f), new SearchFilter(null, Visibility.PUBLIC, "c\" or true"), 50);
        var request = ArgumentCaptor.forClass(SearchReq.class); then(sdk).should().search(request.capture());
        assertThat(request.getValue().getFilter()).contains("model_version == \"test-model\"", "category_id == \"c\\\" or true\"");
        assertThat(request.getValue().getSearchParams()).containsEntry("ef", 64);
    }
    @Test @DisplayName("读取已有向量采用强一致批量查询，并返回复用所需摘要与模型")
    void readsStoredVectors() {
        ready(true, 2); var doc = SearchTestData.document("a1", "database");
        given(sdk.query(any())).willReturn(QueryResp.builder().queryResults(List.of(QueryResp.QueryResult.builder().entity(Map.of(
                "asset_id", "a1", "version_id", "v1", "text_hash", doc.textHash(), "model_version", "test-model", "embedding", List.of(3f, 4f))).build())).build());
        var found = client.find(List.of("a1")); assertThat(found.get("a1").embedding()).containsExactly(.6f, .8f);
        assertThat(found.get("a1").textHash()).isEqualTo(doc.textHash());
        var request = ArgumentCaptor.forClass(QueryReq.class); then(sdk).should().query(request.capture());
        assertThat(request.getValue().getConsistencyLevel()).isEqualTo(ConsistencyLevel.STRONG);
    }
    @Test @DisplayName("SDK原始异常转换成公共503，不泄露内部信息")
    void hidesSdkFailure() {
        given(sdk.hasCollection(any())).willThrow(new IllegalStateException("sensitive-detail"));
        assertThatThrownBy(client::ensureReady).isInstanceOfSatisfying(BizException.class, ex -> assertThat(ex.getCode()).isEqualTo(10009)).hasMessageNotContaining("sensitive-detail");
    }
}
