package com.openjiuwen.distribution.search.client;

import com.openjiuwen.distribution.search.SearchTestData;
import com.openjiuwen.distribution.search.model.*;
import com.openjiuwen.common.enums.*;
import com.openjiuwen.common.search.SearchFilter;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.io.TempDir;
import java.nio.file.Path;
import java.util.*;
import static org.assertj.core.api.Assertions.*;

/** 真实Lucene索引上的中文召回、更新删除和快照失败切换测试。 */
class LuceneBm25IndexTest {
    @TempDir Path directory;
    private LuceneBm25Index index;
    @BeforeEach void setup() {
        var props = SearchTestData.properties(); props.setLocalDirectory(directory.toString()); index = new LuceneBm25Index(props, SearchTestData.mapper());
    }
    @AfterEach void close() { index.close(); }
    @Test @DisplayName("真实中文及英文分词，标量过滤不包含私有或其他类型资产")
    void retrievesAndFilters() {
        index.upsert(List.of(SearchTestData.document("a1", "数据库 SQL 审核助手"), SearchTestData.document("a2", "销售合同生成"),
                SearchTestData.document("a3", "SQL 数据库审核", Visibility.PRIVATE, "v1")));
        assertThat(index.search("数据库", SearchFilter.publicMarket(), 50)).extracting(RecallHit::assetId).containsExactly("a1");
        assertThat(index.search("SQL", new SearchFilter(null, null, null), 50)).extracting(RecallHit::assetId).containsExactlyInAnyOrder("a1", "a3");
        assertThat(index.search("SQL", new SearchFilter(AssetType.AGENT_MCP, null, null), 50)).isEmpty();
        assertThat(index.search("SQL", new SearchFilter(null, null, "other"), 50)).isEmpty();
    }
    @Test @DisplayName("资产更新后旧文本消失，删除后快照不含已删除文档")
    void updatesAndDeletes() {
        index.upsert(List.of(SearchTestData.document("a1", "database"))); index.upsert(List.of(SearchTestData.document("a1", "sales")));
        assertThat(index.search("database", SearchFilter.publicMarket(), 50)).isEmpty();
        assertThat(index.search("sales", SearchFilter.publicMarket(), 50)).hasSize(1);
        index.delete(List.of("a1")); var exported = new ArrayList<SearchDocument>(); index.visit(exported::add); assertThat(exported).isEmpty();
    }
    @Test @DisplayName("损坏来源不能覆盖旧视图，完整来源原子替换")
    void failedSnapshotKeepsOldView() {
        index.upsert(List.of(SearchTestData.document("old", "database")));
        assertThatThrownBy(() -> index.replaceAll(consumer -> {
            consumer.accept(SearchTestData.document("new", "sales")); throw new IllegalArgumentException("broken");
        })).isInstanceOf(IllegalArgumentException.class);
        assertThat(index.search("database", SearchFilter.publicMarket(), 50)).extracting(RecallHit::assetId).containsExactly("old");
        index.replaceAll(consumer -> consumer.accept(SearchTestData.document("new", "sales")));
        assertThat(index.search("database", SearchFilter.publicMarket(), 50)).isEmpty();
        assertThat(index.search("sales", SearchFilter.publicMarket(), 50)).extracting(RecallHit::assetId).containsExactly("new");
    }
    @Test @DisplayName("冷节点与已装载的空目录语义不同")
    void emptyButInitializedIsValid() {
        assertThat(index.isReady()).isFalse(); assertThatThrownBy(() -> index.search("SQL", SearchFilter.publicMarket(), 50)).isInstanceOf(com.openjiuwen.common.error.BizException.class);
        index.replaceAll(consumer -> { }); assertThat(index.isReady()).isTrue(); assertThat(index.search("SQL", SearchFilter.publicMarket(), 50)).isEmpty();
    }
}
