package com.openjiuwen.distribution.search.index;

import com.openjiuwen.distribution.search.config.SearchProperties;
import com.openjiuwen.common.data.entity.*;
import com.openjiuwen.common.data.service.*;
import com.openjiuwen.common.error.BizException;
import com.openjiuwen.common.search.AssetPackageSummaryReader;
import com.openjiuwen.common.storage.StorageService;
import com.openjiuwen.common.storage.StorageWriteScope;
import org.junit.jupiter.api.*;
import java.io.ByteArrayInputStream;
import java.util.*;
import static org.assertj.core.api.Assertions.*;
import static org.mockito.BDDMockito.*;

/** 白名单检索文本和有效版本选择测试，不把完整包、用户、审核或统计字段交给模型。 */
class AssetIndexSourceTest {
    private final MarketAssetsService assets = mock(MarketAssetsService.class);
    private final MarketAssetVersionsService versions = mock(MarketAssetVersionsService.class);
    private final MarketCategoriesService categories = mock(MarketCategoriesService.class);
    private final AssetPackageSummaryReader summaries = mock(AssetPackageSummaryReader.class);
    private final StorageService storage = mock(StorageService.class);
    private final SearchProperties properties = new SearchProperties();
    private final AssetIndexSource source = new AssetIndexSource(assets, versions, categories, summaries, storage, properties);
    private MarketAssets asset;
    private MarketAssetVersions version;
    /** 模拟已发布资产和共用SQL解析出来的有效版本。 */
    @BeforeEach void setup() {
        asset = MarketAssets.builder().assetId("a").assetType("skill").lifecycle("published").visibility("private").name("sql-helper")
                .displayName("SQL助手").description("检查\n 数据库").tags("SQL,审核").publisherId("secret_publisher").categoryId("c").build();
        version = MarketAssetVersions.builder().assetId("a").versionId("v1").version("1.0.0").filePath("pkg/a/1.0.0/package.zip")
                .fileSize(10L).artifactSha256("a".repeat(64)).moderationStatus("APPROVED").publishResult("success").build();
        given(assets.listByIds(anyCollection())).willReturn(List.of(asset));
        given(versions.findLatestAvailable(anyList())).willReturn(List.of(version));
        given(categories.listByIds(anyCollection())).willReturn(List.of(MarketCategories.builder().categoryId("c").name("数据库").build()));
        given(storage.open(anyString(), isNull())).willReturn(new ByteArrayInputStream(new byte[0]));
        given(summaries.read(any(), eq("sql-helper"), eq(10L), eq("a".repeat(64)))).willReturn("安全审查");
    }
    @Test @DisplayName("按文档六个文本字段拼接，并复用有效版本，私有资产不写身份字段")
    void onlyIndexesWhitelistedText() {
        var doc = source.load(List.of("a"), () -> { }).get(0);
        assertThat(doc.retrievalText()).isEqualTo("SQL助手 sql-helper 检查 数据库 SQL,审核 数据库 安全审查").doesNotContain("secret_publisher", "APPROVED");
        assertThat(doc.versionId()).isEqualTo("v1"); assertThat(doc.textHash()).hasSize(64);
    }
    @Test @DisplayName("索引摘要读取采用数据库中的新上传目录，不重新推导固定路径")
    void readsPersistedIsolatedObject() {
        String key = StorageWriteScope.allocate().packageFile("a", "1.0.0").key(); version.setFilePath(key);
        assertThat(source.load(List.of("a"), () -> { })).hasSize(1);
        then(storage).should().open(key, null); then(storage).shouldHaveNoMoreInteractions();
    }
    @Test @DisplayName("资产下架时不打开包、不查有效版本，供编排移除双索引")
    void offlineDoesNotReadPackage() {
        asset.setLifecycle("offline"); assertThat(source.load(List.of("a"), () -> { })).isEmpty();
        then(storage).shouldHaveNoInteractions(); then(versions).shouldHaveNoInteractions();
    }
    @Test @DisplayName("没有有效版本的草稿或审核中版本不进入索引")
    void unavailableVersionDoesNotEnterIndex() {
        given(versions.findLatestAvailable(anyList())).willReturn(List.of());
        assertThat(source.load(List.of("a"), () -> { })).isEmpty(); then(storage).shouldHaveNoInteractions();
    }
    @Test @DisplayName("对象路径漂移和过长模型输入明确失败，不静默生成错误指纹")
    void rejectsInvalidSourceAndLongText() {
        version.setFilePath("pkg/other/1.0.0/package.zip");
        assertThatThrownBy(() -> source.load(List.of("a"), () -> { })).isInstanceOf(BizException.class);
        version.setFilePath("pkg/a/1.0.0/package.zip"); properties.setMaxInputChars(4);
        assertThatThrownBy(() -> source.load(List.of("a"), () -> { })).isInstanceOf(BizException.class);
    }
}
