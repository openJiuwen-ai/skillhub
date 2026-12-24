package com.openjiuwen.starter;

import com.openjiuwen.common.data.service.MarketAssetVersionsService;
import com.openjiuwen.common.data.service.MarketAssetsService;
import com.openjiuwen.common.data.service.MarketCategoriesService;
import com.openjiuwen.common.data.service.SiteConfigService;
import com.openjiuwen.common.data.service.UsersService;
import com.openjiuwen.common.redis.RedisClient;
import com.openjiuwen.common.security.ArtifactPrincipalResolver;
import com.openjiuwen.common.security.ArtifactPrincipal;
import com.openjiuwen.common.security.AccessPrincipal;
import com.openjiuwen.common.security.SystemPermissionEvaluator;
import com.openjiuwen.common.data.entity.Users;
import com.openjiuwen.common.enums.ConsumerType;
import com.openjiuwen.common.enums.RolePermissions;
import com.openjiuwen.common.enums.UserRole;
import com.openjiuwen.common.error.BizException;
import com.openjiuwen.common.error.CommonErrorCode;
import com.openjiuwen.iam.context.AuthContext;
import com.openjiuwen.iam.service.AuthService;
import com.openjiuwen.common.security.AssetAccessEvaluator;
import com.openjiuwen.common.storage.StorageService;
import com.openjiuwen.distribution.controller.ArtifactController;
import com.openjiuwen.distribution.controller.DownloadEventsController;
import com.openjiuwen.distribution.service.DownloadEventsService;
import com.openjiuwen.common.result.PageResult;
import com.openjiuwen.governance.job.StorageDeletionJob;
import com.openjiuwen.marketplace.controller.AssetDetailController;
import com.openjiuwen.marketplace.controller.AssetDeleteController;
import com.openjiuwen.marketplace.controller.AssetLifecycleController;
import com.openjiuwen.marketplace.controller.AssetMarketController;
import com.openjiuwen.marketplace.controller.AssetPackageController;
import com.openjiuwen.marketplace.controller.AssetPublicationController;
import com.openjiuwen.marketplace.controller.VersionDeleteController;
import com.openjiuwen.marketplace.controller.VersionFilesController;
import com.openjiuwen.marketplace.controller.VersionLifecycleController;
import com.openjiuwen.marketplace.mapper.AssetDetailStatisticsMapper;
import com.openjiuwen.marketplace.market.MarketAssetPage;
import com.openjiuwen.marketplace.market.MarketAssetQueryService;
import com.openjiuwen.common.enums.MarketTotalScope;
import org.apache.ibatis.session.SqlSessionFactory;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.context.ApplicationContext;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import java.util.List;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.BDDMockito.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

/** 使用真实启动入口验证改名后的跨模块装配；数据库隔离，存储与 Redis 不访问外部服务。 */
@SpringBootTest(classes = SkillHubApplication.class, properties = {
        "spring.datasource.url=jdbc:h2:mem:module_migration;MODE=MySQL",
        "spring.datasource.driver-class-name=org.h2.Driver",
        "spring.datasource.username=sa",
        "spring.datasource.password=",
        "skillhub.storage.enabled=true",
        "skillhub.storage.endpoint=http://localhost:19000",
        "skillhub.storage.public-endpoint=http://localhost:19000",
        "skillhub.storage.access-key=migration-test",
        "skillhub.storage.secret-key=migration-test",
        "skillhub.storage.cleanup.enabled=false",
        "skillhub.draft-cleanup.enabled=false",
        "skillhub.search.enabled=false"
})
@ActiveProfiles("module-migration-test")
@AutoConfigureMockMvc
@MockitoBean(types = {RedisClient.class, StorageService.class, StorageDeletionJob.class})
class ModuleMigrationIntegrationTest {
    /** 使用完整启动上下文，确保旧目录中的接口不会因漏迁移而从应用中消失。 */
    @Autowired
    private ApplicationContext context;

    /** 工厂启动时加载所有业务模块的 Mapper XML，能够暴露空文件和旧包名。 */
    @Autowired
    private SqlSessionFactory sessions;

    /** 使用真实Filter、MVC和Controller验证匿名入口，列表数据替身避免查询开发库或启动真实检索。 */
    @Autowired
    private MockMvc mvc;

    @MockitoBean
    private MarketAssetQueryService market;

    /** 隔离真实账号后端，仍使用实际Filter、Controller及公共鉴权契约验证访问边界。 */
    @MockitoBean
    private ArtifactPrincipalResolver principals;

    @MockitoBean
    private SystemPermissionEvaluator permissions;

    @MockitoBean
    private AuthService authentication;

    /** 分页业务SQL由distribution隔离数据库测试覆盖，此处验证实际Filter和接口装配。 */
    @MockitoBean
    private DownloadEventsService downloads;

    /** 只允许列表GET匿名通过；同路径其他方法及资产详情、版本、上传等相邻接口保持受保护。 */
    @Test
    void anonymousAssetListPassesActualAuthFilterWithoutOpeningOtherRoutes() throws Exception {
        given(market.list(any())).willReturn(new MarketAssetPage(List.of(), 0, 1, 10, false, MarketTotalScope.DATABASE));
        mvc.perform(get("/api/v1/assets")).andExpect(status().isOk())
                .andExpect(jsonPath("$.data.totalDownloadCount").doesNotExist());
        mvc.perform(post("/api/v1/assets")).andExpect(status().isUnauthorized());
        mvc.perform(post("/api/v1/assets/create")).andExpect(status().isUnauthorized());
        mvc.perform(post("/api/v1/assets/delete")).andExpect(status().isUnauthorized());
        mvc.perform(post("/api/v1/assets/draft/save")).andExpect(status().isUnauthorized());
        mvc.perform(get("/api/v1/assets/A001")).andExpect(status().isUnauthorized());
        mvc.perform(get("/api/v1/assets/A001/versions")).andExpect(status().isUnauthorized());
        mvc.perform(get("/api/v1/artifacts/A001/meta")).andExpect(status().isUnauthorized());
        mvc.perform(get("/api/v1/downloads")).andExpect(status().isUnauthorized());
        then(market).should(times(1)).list(any());
    }

    /** 新名称参数仍使用同一个匿名市场入口，不触发登录解析或把显示名当作当前用户。 */
    @Test
    void publisherNameFilterKeepsPublishedListAnonymousThroughActualFilter() throws Exception {
        given(market.list(any())).willReturn(new MarketAssetPage(List.of(), 0, 1, 10, false, MarketTotalScope.DATABASE));
        mvc.perform(get("/api/v1/assets").param("publisherName", " 作者 "))
                .andExpect(status().isOk()).andExpect(jsonPath("$.data.total").value(0));
        then(market).should().list(argThat(query -> "作者".equals(query.criteria(true).publisherName())));
        then(principals).shouldHaveNoInteractions(); then(permissions).shouldHaveNoInteractions();
    }

    /** 认证Filter放行列表入口不等于草稿公开，缺少登录凭据时必须返回401。 */
    @Test
    void draftQueryRequiresLoginThroughActualAuthFilter() throws Exception {
        given(principals.resolve(null)).willReturn(ArtifactPrincipal.anonymous());
        mvc.perform(get("/api/v1/assets").param("lifecycle", "draft")).andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.code").value(10002));
        mvc.perform(get("/api/v1/assets").param("lifecycle", "deprecated")).andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.code").value(10002));
        then(market).shouldHaveNoInteractions(); then(permissions).shouldHaveNoInteractions();
    }

    /** 即使Filter将公开入口的失效令牌降级为匿名，草稿分支也会严格解析原始凭据并拒绝。 */
    @Test
    void expiredTokenCannotUsePublicFilterFallbackToReadDrafts() throws Exception {
        String credential = "Bearer expired-draft-token";
        given(authentication.authenticate(credential)).willThrow(new BizException(CommonErrorCode.UNAUTHORIZED));
        given(principals.resolve(credential)).willThrow(new BizException(CommonErrorCode.UNAUTHORIZED));
        mvc.perform(get("/api/v1/assets").param("lifecycle", "draft").header("Authorization", credential))
                .andExpect(status().isUnauthorized()).andExpect(jsonPath("$.code").value(10002));
        mvc.perform(get("/api/v1/assets").param("lifecycle", "deprecated").header("Authorization", credential))
                .andExpect(status().isUnauthorized()).andExpect(jsonPath("$.code").value(10002));
        then(market).shouldHaveNoInteractions(); then(permissions).shouldHaveNoInteractions();
    }

    /** 同一路径的登录草稿能通过完整Filter链，并使用可信主体而非前端指定的用户或角色。 */
    @Test
    void authenticatedDraftUsesTrustedIdentityThroughActualAuthFilter() throws Exception {
        String credential = "Bearer valid-draft-token";
        var principal = new ArtifactPrincipal("u1", null, ConsumerType.USER, "u1");
        var context = AuthContext.builder().user(Users.builder().userId("u1").status("active").build())
                .role(UserRole.SYSTEM_ADMIN).permissions(Set.of(RolePermissions.ASSET_VIEW.getCode())).build();
        given(authentication.authenticate(credential)).willReturn(context);
        given(authentication.toAccessPrincipal(context)).willReturn(AccessPrincipal.builder().userId("u1")
                .role(UserRole.SYSTEM_ADMIN).permissions(context.getPermissions()).build());
        given(principals.resolve(credential)).willReturn(principal);
        given(market.list(eq(principal), any())).willReturn(new MarketAssetPage(List.of(), 0, 1, 10, false, MarketTotalScope.DATABASE));
        mvc.perform(get("/api/v1/assets").param("lifecycle", "draft").param("publisherId", "u2")
                .param("userId", "u2").param("publisherName", "其他作者").param("role", "SYSTEM_ADMIN").header("Authorization", credential))
                .andExpect(status().isOk()).andExpect(jsonPath("$.data.totalDownloadCount").doesNotExist());
        then(permissions).should().require(principal, RolePermissions.ASSET_VIEW);
        then(market).should().list(eq(principal), argThat(query -> "其他作者".equals(query.criteria(true).publisherName())));
        then(market).should(never()).list(any(com.openjiuwen.marketplace.market.MarketAssetQuery.class));
    }

    /** 下载流水是独立受保护路由；失效令牌不会复用正常市场的匿名回退。 */
    @Test
    void invalidTokenCannotReadDownloadEventsThroughActualFilter() throws Exception {
        String credential = "Bearer expired-downloads-token";
        given(authentication.authenticate(credential)).willThrow(new BizException(CommonErrorCode.UNAUTHORIZED));
        mvc.perform(get("/api/v1/downloads").header("Authorization", credential))
                .andExpect(status().isUnauthorized()).andExpect(jsonPath("$.code").value(10002));
        then(downloads).shouldHaveNoInteractions(); then(principals).shouldHaveNoInteractions();
    }

    /** 具有统计查看权限的真实登录上下文通过Filter后，Controller仍校验统一权限契约。 */
    @Test
    void authenticatedStatisticsQueryPassesActualFilterAndEnforcesPermission() throws Exception {
        String credential = "Bearer downloads-reviewer-token";
        var principal = new ArtifactPrincipal("reviewer", null, ConsumerType.USER, "reviewer");
        var auth = AuthContext.builder().user(Users.builder().userId("reviewer").status("active").build())
                .role(UserRole.REVIEWER).permissions(Set.of(RolePermissions.STATS_VIEW.getCode())).build();
        given(authentication.authenticate(credential)).willReturn(auth);
        given(authentication.toAccessPrincipal(auth)).willReturn(AccessPrincipal.builder().userId("reviewer")
                .role(UserRole.REVIEWER).permissions(auth.getPermissions()).build());
        given(principals.resolve(credential)).willReturn(principal);
        given(downloads.queryPage(any())).willReturn(PageResult.empty(1, 10));
        mvc.perform(get("/api/v1/downloads").header("Authorization", credential))
                .andExpect(status().isOk()).andExpect(jsonPath("$.data.total").value(0));
        then(permissions).should().require(principal, RolePermissions.STATS_VIEW);
        then(downloads).should().queryPage(any());

        willThrow(new BizException(CommonErrorCode.FORBIDDEN)).given(permissions).require(principal, RolePermissions.STATS_VIEW);
        mvc.perform(get("/api/v1/downloads").header("Authorization", credential))
                .andExpect(status().isForbidden()).andExpect(jsonPath("$.code").value(10003));
        then(downloads).should(times(1)).queryPage(any());
    }

    @Test
    @DisplayName("新模块保留资产接口、鉴权及共享表写归属服务")
    void assemblesAssetManagementAcrossRenamedModules() {
        // 审核扫描线程池也是 Executor，Boot 因此会回退 applicationTaskExecutor；必须由公共配置补回
        assertThat(context.containsBean("applicationTaskExecutor")).isTrue();
        for (Class<?> type : new Class<?>[]{
                AssetDetailController.class, AssetDeleteController.class, AssetLifecycleController.class, AssetMarketController.class,
                AssetPackageController.class, AssetPublicationController.class, VersionDeleteController.class,
                VersionFilesController.class, VersionLifecycleController.class, ArtifactController.class, DownloadEventsController.class,
                ArtifactPrincipalResolver.class, AssetAccessEvaluator.class,
                UsersService.class, MarketCategoriesService.class, MarketAssetsService.class,
                MarketAssetVersionsService.class, SiteConfigService.class
        }) {
            assertThat(context.getBeansOfType(type)).as(type.getName()).hasSize(1);
        }
    }

    @Test
    @DisplayName("资产详情统计 Mapper 与 XML 按新包名绑定，旧包不再注册")
    void bindsStatisticsSqlToRenamedMapper() {
        var configuration = sessions.getConfiguration();
        assertThat(context.getBeansOfType(AssetDetailStatisticsMapper.class)).hasSize(1);
        assertThat(configuration.hasStatement(AssetDetailStatisticsMapper.class.getName() + ".selectStatistics")).isTrue();
        assertThat(configuration.getMapperRegistry().getMappers()).allSatisfy(mapper ->
                assertThat(mapper.getPackageName()).doesNotStartWith("com.openjiuwen.auth")
                        .doesNotStartWith("com.openjiuwen.assetservice")
                        .doesNotStartWith("com.openjiuwen.assetpublic"));
    }
}
