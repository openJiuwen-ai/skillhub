package com.openjiuwen.marketplace.detail;

import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import com.openjiuwen.marketplace.mapper.AssetDetailStatisticsMapper;
import com.openjiuwen.common.data.entity.*;
import com.openjiuwen.common.data.query.AssetVersionScope;
import com.openjiuwen.common.data.service.*;
import com.openjiuwen.common.enums.*;
import com.openjiuwen.common.error.*;
import com.openjiuwen.common.security.*;
import com.openjiuwen.common.statistics.*;
import org.junit.jupiter.api.Test;
import java.math.BigDecimal;
import java.util.*;
import static org.assertj.core.api.Assertions.*;
import static org.mockito.BDDMockito.*;

/** 详情编排仅信任统一权限结果，管理标记与授权范围不能混同。 */
class AssetDetailQueryServiceTest {
    private final AssetAccessEvaluator access=mock(AssetAccessEvaluator.class);
    private final MarketAssetsService assets=mock(MarketAssetsService.class);
    private final MarketAssetVersionsService versions=mock(MarketAssetVersionsService.class);
    private final MarketCategoriesService categories=mock(MarketCategoriesService.class);
    private final UsersService users=mock(UsersService.class);
    private final AssetDetailStatisticsMapper statistics=mock(AssetDetailStatisticsMapper.class);
    private final AssetDownloadStatisticsReader downloads=mock(AssetDownloadStatisticsReader.class);
    private final AssetDetailQueryService service=new AssetDetailQueryService(access,assets,versions,categories,users,statistics,downloads);

    /** 真实版本值对象，路径用于断言响应投影不会暴露它。 */
    private MarketAssetVersions version(String id,String status,String publish) {
        return MarketAssetVersions.builder().assetId("a").versionId(id).version("1.0.0").moderationStatus(status).publishResult(publish)
                .fileSize(1024L).filePath("pkg/a/1.0.0/package.zip").artifactSha256("a".repeat(64)).build();
    }
    /** 统一判定桩区分管理目标及有效版本。 */
    private AssetAccessDecision decision(boolean management,MarketAssetVersions target,MarketAssetVersions effective) {
        return new AssetAccessDecision("a",target,effective,new AssetVersionScope("a",true,Set.of()),
                management ? Set.of(AssetAccessAction.VIEW) : Set.of(AssetAccessAction.VIEW,AssetAccessAction.DOWNLOAD),management);
    }
    /** 仅设置资产已有元数据和本模块统计，不依赖MinIO、Redis或模型。 */
    private void metadata(String userId) {
        given(assets.getById("a")).willReturn(MarketAssets.builder().assetId("a").name("skill-a").displayName("测试资产").assetType("skill")
                .visibility("public").lifecycle("published").publisherId("owner").categoryId("c1").tags("SQL， Java,SQL").build());
        given(categories.getById("c1")).willReturn(MarketCategories.builder().name("开发").build());
        given(users.getById("owner")).willReturn(Users.builder().name("作者").build());
        var local=new LocalAssetStatistics(); local.setLikeCount(3);local.setAverageScore(new BigDecimal("4.666"));local.setReviewCount(3);
        local.setLiked(true);local.setStarred(true);given(statistics.selectStatistics("a",userId)).willReturn(local);
        given(downloads.read("a",userId)).willReturn(new AssetDownloadStatistics(7,true));
    }
    @Test void anonymousDetailHasNoInventedPersonalState() {
        var current=version("v1","APPROVED","success"); given(access.decide(ArtifactPrincipal.anonymous(),AssetAccessAction.VIEW,"a",null)).willReturn(decision(false,current,current)); metadata(null);
        var result=service.detail(ArtifactPrincipal.anonymous(),"a");
        assertThat(result.effectiveVersion().versionId()).isEqualTo("v1");assertThat(result.asset().tags()).containsExactly("SQL","Java");
        assertThat(result.statistics().averageScore()).isEqualByComparingTo("4.67");assertThat(result.statistics().downloadCount()).isEqualTo(7);
        assertThat(result.currentUser()).isEqualTo(new AssetDetailResponse.CurrentUser(false,false,false,false));
        assertThat(result.permissions().canDownload()).isTrue();assertThat(result.permissions().canViewAllVersions()).isFalse();
        then(versions).shouldHaveNoInteractions();
    }
    @Test void managementDisplayIsNotPublicEffectiveVersionOrDownloadGrant() {
        var principal=new ArtifactPrincipal("owner",null,ConsumerType.USER,"owner");
        given(access.decide(principal,AssetAccessAction.VIEW,"a",null)).willReturn(decision(true,version("draft","DRAFT","pending"),null));metadata("owner");
        var result=service.detail(principal,"a");assertThat(result.displayVersion().versionId()).isEqualTo("draft");
        assertThat(result.effectiveVersion()).isNull();assertThat(result.permissions().canDownload()).isFalse();
        assertThat(result.currentUser().loggedIn()).isTrue();assertThat(result.currentUser().liked()).isTrue();
        assertThat(result.currentUser().hasDownloaded()).isTrue();
    }

    /** 普通用户的个人互动状态只能按可信登录ID读取，不能使用资产作者或客户端用户参数。 */
    @Test void loggedInDetailReadsCurrentUsersOwnState() {
        var principal=new ArtifactPrincipal("viewer",null,ConsumerType.USER,"viewer");
        var current=version("v1","APPROVED","success");
        given(access.decide(principal,AssetAccessAction.VIEW,"a",null)).willReturn(decision(false,current,current));
        metadata("viewer");
        var result=service.detail(principal,"a");
        assertThat(result.asset().publisherId()).isEqualTo("owner");
        assertThat(result.currentUser()).isEqualTo(new AssetDetailResponse.CurrentUser(true,true,true,true));
        assertThat(result.permissions().canViewAllVersions()).isFalse();
        then(statistics).should().selectStatistics("a","viewer");
        then(downloads).should().read("a","viewer");
        then(versions).shouldHaveNoInteractions();
    }
    @Test void groupKeyDoesNotInheritCreatorsPersonalInteractions() {
        var principal = new ArtifactPrincipal(null, "group-1", ConsumerType.APP, "owner");
        var current = version("v1", "APPROVED", "success");
        given(access.decide(principal, AssetAccessAction.VIEW, "a", null)).willReturn(decision(false, current, current));
        metadata(null);
        var result = service.detail(principal, "a");
        assertThat(result.currentUser()).isEqualTo(new AssetDetailResponse.CurrentUser(false, false, false, false));
        then(statistics).should().selectStatistics("a", null);
        then(downloads).should().read("a", null);
    }
    @Test void deniedResourceDoesNotLoadPrivateStatistics() {
        var principal=new ArtifactPrincipal("viewer",null,ConsumerType.USER,"viewer");
        given(access.decide(principal,AssetAccessAction.VIEW,"a",null)).willThrow(new BizException(CommonErrorCode.NOT_FOUND));
        assertThatThrownBy(()->service.detail(principal,"a")).isInstanceOf(BizException.class);
        then(statistics).shouldHaveNoInteractions();then(downloads).shouldHaveNoInteractions();then(assets).shouldHaveNoInteractions();
    }
    @Test void allVersionScopeDoesNotMeanAllStatesAndTotalsArePreserved() {
        var principal=new ArtifactPrincipal("viewer",null,ConsumerType.USER,"viewer");
        var version=version("v1","APPROVED","success"); var scope=decision(false,version,version);
        given(access.decide(principal,AssetAccessAction.VIEW,"a",null)).willReturn(scope);
        var query=new AssetVersionPageQuery();var page=new Page<MarketAssetVersions>(1,10,65);page.setRecords(List.of(version));
        given(versions.findVisiblePage(any(),eq(scope.versionScope()),eq(false))).willReturn(page);
        var result=service.versions(principal,"a",query);
        assertThat(result.getTotal()).isEqualTo(65);assertThat(result.getPages()).isEqualTo(7);assertThat(result.getRecords().get(0).isEffective()).isTrue();
        then(versions).should().findVisiblePage(any(),eq(scope.versionScope()),eq(false));
    }
    @Test void trustedManagementFlagEnablesAllStatesWithoutEffectiveVersion() {
        var principal=new ArtifactPrincipal("owner",null,ConsumerType.USER,"owner");var draft=version("draft","DRAFT","pending");var scope=decision(true,draft,null);
        given(access.decide(principal,AssetAccessAction.VIEW,"a",null)).willReturn(scope);
        var page=new Page<MarketAssetVersions>(1,10,1);page.setRecords(List.of(draft));
        given(versions.findVisiblePage(any(),eq(scope.versionScope()),eq(true))).willReturn(page);
        assertThat(service.versions(principal,"a",new AssetVersionPageQuery()).getRecords().get(0).isEffective()).isFalse();
    }

    /** 已登录但无资源访问范围时，在执行版本分页和COUNT之前拒绝，避免泄露版本数量。 */
    @Test void deniedVersionListDoesNotReadVersions() {
        var principal=new ArtifactPrincipal("viewer",null,ConsumerType.USER,"viewer");
        given(access.decide(principal,AssetAccessAction.VIEW,"a",null)).willThrow(new BizException(CommonErrorCode.NOT_FOUND));
        assertThatThrownBy(()->service.versions(principal,"a",new AssetVersionPageQuery()))
                .isInstanceOfSatisfying(BizException.class,error->assertThat(error.getCode()).isEqualTo(10004));
        then(versions).shouldHaveNoInteractions();
    }
    @Test void pagingUsesCommonDefaultsAndRejectsOverflow() {
        var query=new AssetVersionPageQuery();query.setPageNum(-1L);query.setPageSize(1000L);
        assertThat(query.number()).isEqualTo(1);assertThat(query.size()).isEqualTo(100);
        query.setPageNum(Long.MAX_VALUE); assertThatThrownBy(query::validateOffset).isInstanceOf(BizException.class);
    }
}
