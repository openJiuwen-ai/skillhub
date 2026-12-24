package com.openjiuwen.marketplace.market;

import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import com.openjiuwen.common.data.entity.*;
import com.openjiuwen.common.data.query.AssetVersionScope;
import com.openjiuwen.common.data.service.*;
import com.openjiuwen.common.enums.*;
import com.openjiuwen.common.security.*;
import org.junit.jupiter.api.*;
import java.util.*;
import static org.assertj.core.api.Assertions.*;
import static org.mockito.BDDMockito.*;

/** 公开卡片投影、有限召回回表及分页总数的独立验证。 */
class MarketAssetReadServiceTest {
    private final MarketAssetsService assets=mock(MarketAssetsService.class);
    private final MarketCategoriesService categories=mock(MarketCategoriesService.class);
    private final UsersService users=mock(UsersService.class);
    private final AssetAccessEvaluator access=mock(AssetAccessEvaluator.class);
    private final MarketAssetVersionsService versions=mock(MarketAssetVersionsService.class);
    private final MarketAssetReadService reads=new MarketAssetReadService(assets,categories,users,access,versions);

    /** 构造不带存储地址等私有字段的公开源数据。 */
    private MarketAssets asset(String id) {
        return MarketAssets.builder().assetId(id).assetType("skill").name(id).displayName("显示名")
                .visibility("public").lifecycle("published").categoryId("c1").publisherId("u1").tags(" SQL，Java,SQL ").build();
    }
    /** 当前有效版本由统一准入服务提供，不读取召回索引版本。 */
    private AssetAccessDecision decision(String id) {
        var version=MarketAssetVersions.builder().assetId(id).versionId("current-"+id).version("1.0.0").moderationStatus("APPROVED").publishResult("success").build();
        return new AssetAccessDecision(id,version,version,new AssetVersionScope(id,true,Set.of()),Set.of(AssetAccessAction.VIEW));
    }
    /** 分类与发布者批量装配，无逐条SQL。 */
    private void names() {
        given(categories.listByIds(Set.of("c1"))).willReturn(List.of(MarketCategories.builder().categoryId("c1").name("开发").build()));
        given(users.listByIds(Set.of("u1"))).willReturn(List.of(Users.builder().userId("u1").name("发布者").build()));
    }
    @Test void filtersBeforePaginationAndPreservesFusionOrder() {
        var query=new MarketAssetQuery(); query.setKeyword("语义词"); query.setPageSize(1L); query.setPageNum(2L);
        var ids=List.of("b","denied","a");
        given(assets.findMarketCandidates(query.criteria(false),ids)).willReturn(List.of(asset("a"),asset("denied"),asset("b")));
        given(access.decideBatch(ArtifactPrincipal.anonymous(),AssetAccessAction.VIEW,List.of("a","denied","b")))
                .willReturn(Map.of("a",decision("a"),"b",decision("b"))); names();
        var page=reads.candidates(query,ids,true);
        assertThat(page.getTotal()).isEqualTo(2); assertThat(page.getPages()).isEqualTo(2); assertThat(page.isDegraded()).isTrue();
        assertThat(page.getTotalScope()).isEqualTo(MarketTotalScope.CANDIDATES);
        assertThat(page.getRecords()).extracting(MarketAssetCard::assetId).containsExactly("a");
        var card=page.getRecords().get(0); assertThat(card.versionId()).isEqualTo("current-a");
        assertThat(card.tags()).containsExactly("SQL","Java"); assertThat(card.publisherName()).isEqualTo("发布者"); assertThat(card.categoryName()).isEqualTo("开发");
        then(categories).should().listByIds(Set.of("c1")); then(users).should().listByIds(Set.of("u1"));
    }
    @Test void keepsDatabaseTotalInsteadOfCurrentPageSize() {
        var query=new MarketAssetQuery(); var source=new Page<MarketAssets>(1,10,65); source.setRecords(List.of(asset("a")));
        given(assets.findMarketPage(any(),eq(query.criteria(true)))).willReturn(source);
        given(access.decideBatch(ArtifactPrincipal.anonymous(),AssetAccessAction.VIEW,List.of("a"))).willReturn(Map.of("a",decision("a"))); names();
        var result=reads.database(query,false);
        assertThat(result.getTotal()).isEqualTo(65); assertThat(result.getPages()).isEqualTo(7); assertThat(result.getRecords()).hasSize(1);
        assertThat(result.getTotalScope()).isEqualTo(MarketTotalScope.DATABASE);
        assertThat(result.getRecords()).extracting(MarketAssetCard::lifecycle).containsOnly(Lifecycle.PUBLISHED);
    }
    @Test void emptyCandidatesAvoidDatabaseAndOutOfRangeKeepsTotal() {
        var query=new MarketAssetQuery(); query.setPageNum(3L); query.setPageSize(1L);
        assertThat(reads.candidates(query,List.of(),false).getTotal()).isZero(); then(assets).shouldHaveNoInteractions();
        given(assets.findMarketCandidates(query.criteria(false),List.of("a"))).willReturn(List.of(asset("a")));
        given(access.decideBatch(ArtifactPrincipal.anonymous(),AssetAccessAction.VIEW,List.of("a"))).willReturn(Map.of("a",decision("a"))); names();
        var page=reads.candidates(query,List.of("a"),false); assertThat(page.getTotal()).isEqualTo(1); assertThat(page.getRecords()).isEmpty();
    }
    @Test void rechecksFreshPublicStateEvenWithAllowedDecision() {
        var query=new MarketAssetQuery(); var row=asset("a"); row.setVisibility("private");
        given(assets.findMarketCandidates(query.criteria(false),List.of("a"))).willReturn(List.of(row));
        given(access.decideBatch(ArtifactPrincipal.anonymous(),AssetAccessAction.VIEW,List.of("a"))).willReturn(Map.of("a",decision("a"))); names();
        assertThat(reads.candidates(query,List.of("a"),false).getTotal()).isZero();
    }

    /** 装配边界再次检查归属，错误数据源不能向当前用户返回他人的草稿。 */
    @Test void draftAssemblyRejectsWrongPublisherBeforeVersionAndDisplayLookups() {
        var query = new MarketAssetQuery(); query.setLifecycle(Lifecycle.DRAFT);
        var user = new ArtifactPrincipal("u1", null, ConsumerType.USER, "u1");
        var wrong = asset("a"); wrong.setPublisherId("u2");
        var page = new Page<MarketAssets>(1, 10, 1); page.setRecords(List.of(wrong));
        given(assets.findDraftPage(any(), eq(query.criteria(true)), eq("u1"))).willReturn(page);
        assertThatThrownBy(() -> reads.drafts(user, query)).isInstanceOf(com.openjiuwen.common.error.BizException.class);
        then(versions).shouldHaveNoInteractions(); then(users).shouldHaveNoInteractions(); then(categories).shouldHaveNoInteractions();
    }
}
