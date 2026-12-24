package com.openjiuwen.marketplace.market;

import com.openjiuwen.common.enums.*;
import com.openjiuwen.common.error.BizException;
import com.openjiuwen.common.search.*;
import com.openjiuwen.common.security.ArtifactPrincipal;
import org.junit.jupiter.api.Test;
import java.util.List;
import static org.assertj.core.api.Assertions.*;
import static org.mockito.BDDMockito.*;

/** 验证匿名公开市场与登录本人草稿的分流边界，不连接真实embedding、Milvus或数据库。 */
class MarketAssetQueryServiceTest {
    /** 模拟真实只读列表回执，保留分页及检索口径。 */
    private MarketAssetPage page(MarketAssetQuery query, boolean degraded, MarketTotalScope scope) {
        return new MarketAssetPage(List.of(), 0, query.normalizedPageNum(), query.normalizedPageSize(), degraded, scope);
    }

    /** 匿名入口不能借草稿参数进入本人数据查询；拒绝发生在数据读取之前。 */
    @Test void rejectsAnonymousDraftBeforeAnyQuery() {
        var search = mock(AssetSearchService.class); var reads = mock(MarketAssetReadService.class);
        var query = new MarketAssetQuery(); query.setLifecycle(Lifecycle.DRAFT); query.setKeyword("SQL");
        assertThatThrownBy(() -> new MarketAssetQueryService(search, reads).list(query))
                .isInstanceOfSatisfying(BizException.class, ex -> assertThat(ex.getCode()).isEqualTo(10002));
        then(reads).shouldHaveNoInteractions(); then(search).shouldHaveNoInteractions();
    }

    /** 业务直调也校验生命周期及草稿排序，非法参数在读取前拒绝。 */
    @Test void rejectsInvalidLifecycleAndDraftRelevanceBeforeReading() {
        var search = mock(AssetSearchService.class); var reads = mock(MarketAssetReadService.class);
        var queries = new MarketAssetQueryService(search, reads); var query = new MarketAssetQuery();
        for (Lifecycle lifecycle : java.util.Arrays.asList(null, Lifecycle.OFFLINE)) {
            query.setLifecycle(lifecycle); assertThatThrownBy(() -> queries.list(query)).isInstanceOf(BizException.class);
        }
        query.setLifecycle(Lifecycle.DRAFT); query.setKeyword("SQL"); query.setSort(MarketSort.RELEVANCE);
        assertThatThrownBy(() -> queries.list(query)).isInstanceOf(BizException.class);
        query.setSort(null); query.setPageNum(Long.MAX_VALUE);
        assertThatThrownBy(() -> queries.list(query)).isInstanceOf(BizException.class);
        then(reads).shouldHaveNoInteractions(); then(search).shouldHaveNoInteractions();
    }

    /** 废弃资产需要可信用户且直查管理范围，即使带关键词也不触发公开向量检索。 */
    @Test void deprecatedRequiresUserAndAvoidsPublicSearch() {
        var search = mock(AssetSearchService.class); var reads = mock(MarketAssetReadService.class);
        var query = new MarketAssetQuery(); query.setLifecycle(Lifecycle.DEPRECATED); query.setKeyword("SQL");
        var queries = new MarketAssetQueryService(search, reads);
        assertThatThrownBy(() -> queries.list(query)).isInstanceOf(BizException.class);
        var user = new ArtifactPrincipal("u1", null, ConsumerType.USER, "u1");
        given(reads.deprecated(user, query)).willReturn(page(query, false, MarketTotalScope.DATABASE));
        assertThat(queries.list(user, query).getTotalScope()).isEqualTo(MarketTotalScope.DATABASE);
        then(reads).should().deprecated(user, query); then(search).shouldHaveNoInteractions();
    }

    /** 公开市场业务入口不依赖用户身份，保持原有分页结果。 */
    @Test void anonymousListingNeedsNoPrincipalAndKeepsPage() {
        var search = mock(AssetSearchService.class); var reads = mock(MarketAssetReadService.class);
        var query = new MarketAssetQuery(); given(reads.database(query, false)).willReturn(page(query, false, MarketTotalScope.DATABASE));
        var result = new MarketAssetQueryService(search, reads).list(query);
        assertThat(result.getRecords()).isEmpty();
        then(reads).should().database(query, false);
        then(search).shouldHaveNoInteractions();
    }
    @Test void ordinaryDoesNotCallSearch() {
        var search=mock(AssetSearchService.class); var reads=mock(MarketAssetReadService.class); var query=new MarketAssetQuery(); query.setKeyword("  ");
        given(reads.database(query, false)).willReturn(page(query, false, MarketTotalScope.DATABASE));
        new MarketAssetQueryService(search,reads).list(query);
        then(reads).should().database(query,false); then(search).shouldHaveNoInteractions();
    }
    @Test void bothBranchesFailUsesFullDatabasePage() {
        var search=mock(AssetSearchService.class); var reads=mock(MarketAssetReadService.class); var query=new MarketAssetQuery(); query.setKeyword(" SQL ");
        var request=new SearchQuery("SQL",new SearchFilter(null,Visibility.PUBLIC,null));
        given(search.searchMarket(request)).willReturn(new AssetSearchResult(List.of(),true,true));
        given(reads.database(query, true)).willReturn(page(query, true, MarketTotalScope.DATABASE));
        var result = new MarketAssetQueryService(search,reads).list(query);
        assertThat(result.isDegraded()).isTrue();

        then(reads).should().database(query,true); then(reads).shouldHaveNoMoreInteractions();
    }
    @Test void partialFailurePreservesCandidateOrderAndEmptyDoesNotFallback() {
        for (var hits:List.of(List.of(new AssetSearchResult.Hit("b","v1",1),new AssetSearchResult.Hit("a","v2",.5)),List.<AssetSearchResult.Hit>of())) {
            var search=mock(AssetSearchService.class); var reads=mock(MarketAssetReadService.class); var query=new MarketAssetQuery(); query.setKeyword("SQL");
            given(search.searchMarket(any())).willReturn(new AssetSearchResult(hits,true));
            given(reads.candidates(eq(query), anyList(), eq(true))).willReturn(page(query, true, MarketTotalScope.CANDIDATES));
            var result = new MarketAssetQueryService(search,reads).list(query);
            assertThat(result.getTotalScope()).isEqualTo(MarketTotalScope.CANDIDATES);

            then(reads).should().candidates(query,hits.stream().map(AssetSearchResult.Hit::assetId).toList(),true); then(reads).shouldHaveNoMoreInteractions();
        }
    }
    @Test void normalizesPaginationAndRejectsOverflowOrIncompatibleSort() {
        var query=new MarketAssetQuery(); query.setPageNum(-3L); query.setPageSize(900L);
        assertThat(query.normalizedPageNum()).isEqualTo(1); assertThat(query.normalizedPageSize()).isEqualTo(100);
        query.setPageSize(0L); assertThat(query.normalizedPageSize()).isEqualTo(10);
        query.setSort(MarketSort.RELEVANCE); assertThatThrownBy(query::validateMode).isInstanceOf(BizException.class);
        query.setKeyword("SQL"); query.validateMode(); query.setSort(MarketSort.LATEST); assertThatThrownBy(query::validateMode).isInstanceOf(BizException.class);
        query.setSort(null); query.setPageNum(Long.MAX_VALUE); assertThatThrownBy(query::validateMode).isInstanceOf(BizException.class);
    }

    /** 保留列表筛选后的分页及降级信息，超出末页仍保留资产total。 */
    @Test void retainsFilteredPageMetadataAndAssetTotalForEmptyPage() {
        var search = mock(AssetSearchService.class); var reads = mock(MarketAssetReadService.class);
        var queries = new MarketAssetQueryService(search, reads);
        var source = new MarketAssetPage(List.of(), 37, 5, 10, false, MarketTotalScope.DATABASE);
        given(reads.database(any(), eq(false))).willReturn(source);
        var query = new MarketAssetQuery(); query.setPageNum(5L); query.setCategoryId("missing");
        query.setAssetType(AssetType.SKILL); query.setTags(List.of("SQL"));
        var result = queries.list(query);
        assertThat(result.getRecords()).isSameAs(source.getRecords()); assertThat(result.getRecords()).isEmpty();
        assertThat(result.getTotal()).isEqualTo(37); assertThat(result.getPageNum()).isEqualTo(5);
        assertThat(result.getPageSize()).isEqualTo(10); assertThat(result.getPages()).isEqualTo(4);
        assertThat(result.isDegraded()).isFalse(); assertThat(result.getTotalScope()).isEqualTo(MarketTotalScope.DATABASE);
        then(search).shouldHaveNoInteractions();
    }

    /** 正常双路检索保持召回顺序和全部卡片，不改写候选资产total。 */
    @Test void successfulSearchPreservesRankedCardsAndCandidateTotal() {
        var search = mock(AssetSearchService.class); var reads = mock(MarketAssetReadService.class);
        var query = new MarketAssetQuery(); query.setKeyword("SQL");
        var hits = List.of(new AssetSearchResult.Hit("b", "vb", 1), new AssetSearchResult.Hit("a", "va", .5),
                new AssetSearchResult.Hit("b", "vb", .3));
        given(search.searchMarket(any())).willReturn(new AssetSearchResult(hits, false));
        var b = card("b"); var a = card("a");
        var source = new MarketAssetPage(List.of(b, a), 2, 1, 10, false, MarketTotalScope.CANDIDATES);
        given(reads.candidates(query, List.of("b", "a"), false)).willReturn(source);
        var result = new MarketAssetQueryService(search, reads).list(query);
        assertThat(result.getRecords()).containsExactly(b, a); assertThat(result.getTotal()).isEqualTo(2);
        assertThat(result.getTotalScope()).isEqualTo(MarketTotalScope.CANDIDATES); assertThat(result.isDegraded()).isFalse();

        then(reads).should().candidates(query, List.of("b", "a"), false); then(reads).shouldHaveNoMoreInteractions();
    }

    /** 发布者显示名传递到检索回表和SQL降级，仍保持各自total口径，名称不进入向量检索身份。 */
    @Test void publisherNameRemainsAvailableForSearchAndFallbackFiltering() {
        var search = mock(AssetSearchService.class); var reads = mock(MarketAssetReadService.class);
        var query = new MarketAssetQuery(); query.setKeyword("SQL"); query.setPublisherName(" 作者 ");
        given(search.searchMarket(any())).willReturn(
                new AssetSearchResult(List.of(new AssetSearchResult.Hit("a", "va", 1)), false),
                new AssetSearchResult(List.of(), true, true));
        given(reads.candidates(query, List.of("a"), false)).willAnswer(call -> {
            assertThat(query.criteria(false).publisherName()).isEqualTo("作者");
            assertThat(query.criteria(false).likeKeyword()).isNull();
            return page(query, false, MarketTotalScope.CANDIDATES);
        });
        given(reads.database(query, true)).willAnswer(call -> {
            assertThat(query.criteria(true).publisherName()).isEqualTo("作者");
            assertThat(query.criteria(true).likeKeyword()).isEqualTo("%SQL%");
            return page(query, true, MarketTotalScope.DATABASE);
        });
        var queries = new MarketAssetQueryService(search, reads);
        assertThat(queries.list(query).getTotalScope()).isEqualTo(MarketTotalScope.CANDIDATES);
        assertThat(queries.list(query).getTotalScope()).isEqualTo(MarketTotalScope.DATABASE);
        then(reads).should().candidates(query, List.of("a"), false);
        then(reads).should().database(query, true);
    }

    /** 构造安全卡片投影，供验证检索结果和顺序保持不变。 */
    private MarketAssetCard card(String id) {
        return new MarketAssetCard(id, "skill-" + id, id, null, AssetType.SKILL, null, null, List.of("SQL"),
                "u1", null, "v-" + id, "1.0.0", null, null, Lifecycle.PUBLISHED, ModerationStatus.APPROVED);
    }

    /** 本人草稿即使带关键词也只按可信用户查询数据库，不调用公开检索。 */
    @Test void authenticatedDraftUsesOwnerScopeWithoutPublicSearch() {
        var search = mock(AssetSearchService.class); var reads = mock(MarketAssetReadService.class);
        var user = new ArtifactPrincipal("u1", null, ConsumerType.USER, "u1");
        var query = new MarketAssetQuery(); query.setLifecycle(Lifecycle.DRAFT); query.setKeyword("SQL"); query.setSort(MarketSort.LATEST);
        given(reads.drafts(user, query)).willReturn(page(query, false, MarketTotalScope.DATABASE));
        var result = new MarketAssetQueryService(search, reads).list(user, query);
        assertThat(result.isDegraded()).isFalse();
        assertThat(result.getTotalScope()).isEqualTo(MarketTotalScope.DATABASE);
        then(reads).should().drafts(user, query); then(reads).shouldHaveNoMoreInteractions();
        then(search).shouldHaveNoInteractions();
    }

    /** 直接调用带主体入口也必须是真实用户形态，匿名、群组及伪造的群组用户组合都不能读草稿。 */
    @Test void draftBusinessEntryRejectsNonUserPrincipalsBeforeReading() {
        var search = mock(AssetSearchService.class); var reads = mock(MarketAssetReadService.class);
        var query = new MarketAssetQuery(); query.setLifecycle(Lifecycle.DRAFT);
        var queries = new MarketAssetQueryService(search, reads);
        for (ArtifactPrincipal principal : java.util.Arrays.asList(null, ArtifactPrincipal.anonymous(),
                new ArtifactPrincipal(null, "g1", ConsumerType.APP, "owner"),
                new ArtifactPrincipal("owner", "g1", ConsumerType.USER, "owner"),
                new ArtifactPrincipal("u1", null, ConsumerType.ANONYMOUS, "u1"))) {
            assertThatThrownBy(() -> queries.list(principal, query)).isInstanceOf(BizException.class);
        }
        then(reads).shouldHaveNoInteractions(); then(search).shouldHaveNoInteractions();
    }
}
