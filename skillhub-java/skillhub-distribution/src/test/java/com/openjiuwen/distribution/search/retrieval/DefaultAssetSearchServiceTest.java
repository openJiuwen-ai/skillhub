package com.openjiuwen.distribution.search.retrieval;

import com.openjiuwen.distribution.search.model.RecallHit;
import com.openjiuwen.common.data.entity.*;
import com.openjiuwen.common.data.query.AssetVersionScope;
import com.openjiuwen.common.data.service.MarketAssetsService;
import com.openjiuwen.common.enums.*;
import com.openjiuwen.common.search.*;
import com.openjiuwen.common.security.*;
import org.junit.jupiter.api.*;
import org.springframework.beans.factory.ObjectProvider;
import java.util.*;
import static org.assertj.core.api.Assertions.*;
import static org.mockito.BDDMockito.*;

/** 所有召回与降级路径都需公共权限回表，旧索引不能绕过实时准入。 */
class DefaultAssetSearchServiceTest {
    @Test @DisplayName("市场双路失败仅返回降级信号，由市场调用方执行完整LIKE分页")
    void marketFallbackSignalDoesNotExecuteLegacyTopFiftySql() {
        ObjectProvider<HybridSearchService> provider = mock(ObjectProvider.class);
        var assets=mock(MarketAssetsService.class); var access=mock(AssetAccessEvaluator.class);
        var result=new DefaultAssetSearchService(provider,assets,access).searchMarket(new SearchQuery("SQL",null));
        assertThat(result.sqlFallbackRequired()).isTrue(); assertThat(result.degraded()).isTrue(); assertThat(result.hits()).isEmpty();
        then(assets).shouldHaveNoInteractions(); then(access).shouldHaveNoInteractions();
    }
    @Test @DisplayName("单路成功或正常空召回不触发LIKE，私有范围不能传给市场入口")
    void marketEmptyAndPartialFailureKeepRecallSemantics() {
        ObjectProvider<HybridSearchService> provider=mock(ObjectProvider.class); var hybrid=mock(HybridSearchService.class);
        given(provider.getIfAvailable()).willReturn(hybrid); var assets=mock(MarketAssetsService.class); var access=mock(AssetAccessEvaluator.class);
        var service=new DefaultAssetSearchService(provider,assets,access); var query=new SearchQuery("SQL",null);
        given(hybrid.recall(query)).willReturn(new HybridSearchService.RecallResult(List.of(),true,false));
        var result=service.searchMarket(query); assertThat(result.sqlFallbackRequired()).isFalse(); assertThat(result.degraded()).isTrue();
        given(hybrid.recall(query)).willReturn(new HybridSearchService.RecallResult(List.of(),false,false));
        assertThat(service.searchMarket(query).degraded()).isFalse(); then(assets).shouldHaveNoInteractions();
        assertThatThrownBy(()->service.searchMarket(new SearchQuery("SQL",new SearchFilter(null,Visibility.PRIVATE,null))))
                .isInstanceOf(com.openjiuwen.common.error.BizException.class);
    }
    @Test @DisplayName("过滤拒绝访问、下架、转私有和待审资产，保持获准项融合顺序及当前授权版本")
    void filtersAndPreservesOrder() {
        ObjectProvider<HybridSearchService> provider = mock(ObjectProvider.class); var hybrid = mock(HybridSearchService.class);
        var assets = mock(MarketAssetsService.class); var access = mock(AssetAccessEvaluator.class); var query = new SearchQuery("SQL", null);
        given(provider.getIfAvailable()).willReturn(hybrid);
        var ids = List.of("allowed2", "denied", "offline", "private", "pending", "allowed1");
        given(hybrid.recall(query)).willReturn(new HybridSearchService.RecallResult(ids.stream().map(id -> new RecallHit(id, 1)).toList(), false, false));
        given(assets.listByIds(ids)).willReturn(List.of(asset("allowed1", "public", "published"), asset("allowed2", "public", "published"),
                asset("denied", "public", "published"), asset("offline", "public", "offline"), asset("private", "private", "published"), asset("pending", "public", "published")));
        given(access.decideBatch(ArtifactPrincipal.anonymous(), AssetAccessAction.VIEW, ids)).willReturn(Map.of("allowed1", decision("allowed1", "APPROVED"),
                "allowed2", decision("allowed2", "APPROVED"), "offline", decision("offline", "APPROVED"), "private", decision("private", "APPROVED"), "pending", decision("pending", "PENDING")));
        var result = new DefaultAssetSearchService(provider, assets, access).search(ArtifactPrincipal.anonymous(), query);
        assertThat(result.hits()).extracting(AssetSearchResult.Hit::assetId).containsExactly("allowed2", "allowed1");
        assertThat(result.hits()).extracting(AssetSearchResult.Hit::versionId).containsOnly("authorized-current-version");
    }
    @Test @DisplayName("功能关闭走参数化LIKE，仍校验公共准入并标记降级")
    void disabledFallsBackAndStillAuthorizes() {
        ObjectProvider<HybridSearchService> provider = mock(ObjectProvider.class); var assets = mock(MarketAssetsService.class); var access = mock(AssetAccessEvaluator.class);
        given(assets.findSearchFallbackCandidates("100%_SQL", null, "public", null)).willReturn(List.of(asset("a1", "public", "published")));
        given(assets.listByIds(List.of("a1"))).willReturn(List.of(asset("a1", "public", "published")));
        given(access.decideBatch(ArtifactPrincipal.anonymous(), AssetAccessAction.VIEW, List.of("a1"))).willReturn(Map.of("a1", decision("a1", "APPROVED")));
        var result = new DefaultAssetSearchService(provider, assets, access).search(ArtifactPrincipal.anonymous(), new SearchQuery("100%_SQL", null));
        assertThat(result.degraded()).isTrue(); assertThat(result.hits()).hasSize(1);
        then(access).should().decideBatch(ArtifactPrincipal.anonymous(), AssetAccessAction.VIEW, List.of("a1"));
    }
    /** 新鲜数据库标量。 */
    private MarketAssets asset(String id, String visibility, String lifecycle) {
        return MarketAssets.builder().assetId(id).assetType("skill").visibility(visibility).lifecycle(lifecycle).build();
    }
    /** 只使用数据库当前有效版本作为授权输出。 */
    private AssetAccessDecision decision(String id, String status) {
        var version = MarketAssetVersions.builder().assetId(id).versionId("authorized-current-version").moderationStatus(status).publishResult("success").build();
        return new AssetAccessDecision(id, version, version, new AssetVersionScope(id, true, Set.of()), Set.of(AssetAccessAction.VIEW));
    }
}
