package com.openjiuwen.marketplace.controller;

import com.openjiuwen.marketplace.market.*;
import com.openjiuwen.common.enums.*;
import com.openjiuwen.common.error.*;
import com.openjiuwen.common.json.JacksonConfig;
import com.openjiuwen.common.security.*;
import com.openjiuwen.common.web.*;
import org.junit.jupiter.api.*;
import org.springframework.format.support.DefaultFormattingConversionService;
import org.springframework.http.converter.json.*;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.servlet.config.annotation.PathMatchConfigurer;
import org.springframework.web.servlet.mvc.method.annotation.RequestMappingHandlerMapping;
import java.util.List;
import java.time.LocalDateTime;
import static org.assertj.core.api.Assertions.*;
import static org.mockito.BDDMockito.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

/** 使用公共MVC及真实参数校验验证匿名市场与登录本人草稿，其他非公开生命周期不允许查询。 */
class AssetMarketControllerTest {
    private final MarketAssetQueryService market = mock(MarketAssetQueryService.class);
    private final ArtifactPrincipalResolver principals = mock(ArtifactPrincipalResolver.class);
    private final SystemPermissionEvaluator permissions = mock(SystemPermissionEvaluator.class);
    private final ArtifactPrincipal user = new ArtifactPrincipal("u1", null, ConsumerType.USER, "u1");
    private MockMvc mvc;

    /** 保留生产前缀、枚举转换及JSON规则，草稿分支沿用公共登录解析和权限服务。 */
    @BeforeEach void setup() {
        var web = new WebMvcConfig(); var paths = new PathMatchConfigurer() {
            /** 使用生产MVC声明的接口前缀。 */
            public java.util.Map<String, java.util.function.Predicate<Class<?>>> prefixes() { return getPathPrefixes(); }
        }; web.configurePathMatch(paths);
        var conversion = new DefaultFormattingConversionService(); web.addFormatters(conversion);
        var json = Jackson2ObjectMapperBuilder.json(); new JacksonConfig().skillHubJackson2ObjectMapperBuilderCustomizer().customize(json);
        given(principals.resolve(null)).willReturn(ArtifactPrincipal.anonymous());
        given(principals.resolve("Bearer draft-token")).willReturn(user);
        mvc = MockMvcBuilders.standaloneSetup(new AssetMarketController(market, principals, permissions)).setControllerAdvice(new GlobalExceptionHandler())
                .setMessageConverters(new MappingJackson2HttpMessageConverter(json.build()))
                .setConversionService(conversion).setCustomHandlerMapping(() -> {
                    var mapping = new RequestMappingHandlerMapping(); mapping.setPathPrefixes(paths.prefixes()); return mapping;
                }).build();
    }

    /** 不携带任何登录凭据也能查询空列表，响应保留分页及禁止缓存头。 */
    @Test void anonymousUserCanQueryEmptyDatabase() throws Exception {
        given(market.list(any())).willReturn(new MarketAssetPage(List.of(), 0, 1, 10, false, MarketTotalScope.DATABASE));
        mvc.perform(get("/api/v1/assets")).andExpect(status().isOk()).andExpect(header().string("Cache-Control", "no-store"))
                .andExpect(jsonPath("$.code").value(200)).andExpect(jsonPath("$.data.records").isEmpty())
                .andExpect(jsonPath("$.data.total").value(0)).andExpect(jsonPath("$.data.degraded").value(false))
                .andExpect(jsonPath("$.data.totalScope").value("database"))
                .andExpect(jsonPath("$.data.totalDownloadCount").doesNotExist());
        then(market).should(times(1)).list(any());
        then(principals).shouldHaveNoInteractions(); then(permissions).shouldHaveNoInteractions();
    }

    /** 显示名是匿名市场筛选参数，首尾空白归一化，空白不筛选，不创建用户身份。 */
    @Test void bindsPublisherNameWithoutRequiringLoginForPublishedAssets() throws Exception {
        given(market.list(any())).willReturn(new MarketAssetPage(List.of(), 0, 1, 10, false, MarketTotalScope.DATABASE));
        for (String name : List.of(" 作者 ", " \t ", "x".repeat(128))) {
            mvc.perform(get("/api/v1/assets").param("publisherName", name))
                    .andExpect(status().isOk()).andExpect(jsonPath("$.data.total").value(0));
        }
        then(market).should().list(argThat(query -> "作者".equals(query.criteria(true).publisherName())));
        then(market).should().list(argThat(query -> query.criteria(true).publisherName() == null));
        then(market).should().list(argThat(query -> "x".repeat(128).equals(query.criteria(true).publisherName())));
        then(principals).shouldHaveNoInteractions(); then(permissions).shouldHaveNoInteractions();
    }

    /** Controller不使用令牌或伪造身份扩大市场范围；传给业务层的始终只是公开筛选参数。 */
    @Test void publicQueryDoesNotRequireOrConsumeIdentityParameters() throws Exception {
        given(market.list(any())).willAnswer(call -> {
            MarketAssetQuery query = call.getArgument(0); assertThat(query.getLifecycle()).isEqualTo(Lifecycle.PUBLISHED);
            return new MarketAssetPage(List.of(), 0, 1, 10, false, MarketTotalScope.DATABASE);
        });
        mvc.perform(get("/api/v1/assets").param("publisherId", "other").param("userId", "other").param("role", "SYSTEM_ADMIN"))
                .andExpect(status().isOk());
        mvc.perform(get("/api/v1/assets").header("Authorization", "Bearer optional-token")).andExpect(status().isOk());
        then(principals).shouldHaveNoInteractions(); then(permissions).shouldHaveNoInteractions();
    }

    /** 匿名查询仍保留六类资产、重复标签、分类及相关度参数绑定规则。 */
    @Test void bindsEnumCodesAndRepeatedTagParameters() throws Exception {
        given(market.list(any())).willAnswer(call -> {
            MarketAssetQuery query = call.getArgument(0);
            assertThat(query.getAssetType()).isEqualTo(AssetType.AGENT_MCP); assertThat(query.getTags()).containsExactly("SQL", "Java");
            assertThat(query.getSort()).isEqualTo(MarketSort.RELEVANCE); assertThat(query.getCategoryId()).isEqualTo("c1");
            return new MarketAssetPage(List.of(), 0, 2, 5, true, MarketTotalScope.CANDIDATES);
        });
        mvc.perform(get("/api/v1/assets").param("assetType", "agent-mcp").param("tags", "SQL", "Java").param("categoryId", "c1")
                        .param("keyword", "SQL").param("sort", "relevance").param("pageNum", "2").param("pageSize", "5"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.data.totalScope").value("candidates"))
                .andExpect(jsonPath("$.data.totalDownloadCount").doesNotExist());
    }

    /** 默认与显式published均为公开列表，不需要Authorization。 */
    @Test void omittedLifecycleAndPublishedKeepDefaultMarketMode() throws Exception {
        given(market.list(any())).willAnswer(call -> {
            MarketAssetQuery query = call.getArgument(0); assertThat(query.getLifecycle()).isEqualTo(Lifecycle.PUBLISHED);
            return new MarketAssetPage(List.of(), 0, 1, 10, false, MarketTotalScope.DATABASE);
        });
        mvc.perform(get("/api/v1/assets")).andExpect(status().isOk());
        mvc.perform(get("/api/v1/assets").param("lifecycle", "published")).andExpect(status().isOk());
    }

    /** 草稿必须登录，不能从前端传来的用户或角色参数构造身份。 */
    @Test void draftRequiresLoginAndRejectsForgedIdentity() throws Exception {
        mvc.perform(get("/api/v1/assets").param("lifecycle", "draft")).andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.code").value(10002));
        mvc.perform(get("/api/v1/assets").param("lifecycle", "draft").param("userId", "u1")
                .param("publisherId", "u1").param("publisherName", "作者").param("role", "SYSTEM_ADMIN")).andExpect(status().isUnauthorized());
        then(market).shouldHaveNoInteractions(); then(permissions).shouldHaveNoInteractions();
    }

    /** 失效、过期及停用账号令牌由现有解析器拒绝，不使用公开入口的匿名回退。 */
    @Test void draftRejectsInvalidCredentialsBeforeQuery() throws Exception {
        for (String credential : List.of("Bearer invalid", "Bearer expired", "Bearer disabled", "Basic invalid")) {
            given(principals.resolve(credential)).willThrow(new BizException(CommonErrorCode.UNAUTHORIZED));
            mvc.perform(get("/api/v1/assets").param("lifecycle", "draft").header("Authorization", credential))
                    .andExpect(status().isUnauthorized()).andExpect(jsonPath("$.code").value(10002));
        }
        then(market).shouldHaveNoInteractions(); then(permissions).shouldHaveNoInteractions();
    }

    /** 草稿取得可信登录主体及查看权限后再查询，伪造的归属参数不改变传入主体。 */
    @Test void draftUsesAuthenticatedOwnerAndReturnsStoredState() throws Exception {
        var time = LocalDateTime.of(2026, 12, 23, 10, 0);
        var card = new MarketAssetCard("a1", "skill-draft", "草稿", null, AssetType.SKILL, null, null, List.of("SQL"),
                "u1", "作者", "draft-v1", "1.0.0", time, time, Lifecycle.DRAFT, ModerationStatus.DRAFT);
        given(market.list(eq(user), any())).willAnswer(call -> {
            MarketAssetQuery query = call.getArgument(1);
            assertThat(query.isDraft()).isTrue(); assertThat(query.getKeyword()).isEqualTo("SQL");
            assertThat(query.criteria(true).publisherName()).isEqualTo("作者");
            return new MarketAssetPage(List.of(card), 1, 1, 10, false, MarketTotalScope.DATABASE);
        });
        mvc.perform(get("/api/v1/assets").param("lifecycle", "draft").param("keyword", "SQL").param("sort", "latest")
                .param("publisherName", " 作者 ")
                .param("publisherId", "other").param("userId", "other").param("role", "SYSTEM_ADMIN")
                .header("Authorization", "Bearer draft-token"))
                .andExpect(status().isOk()).andExpect(header().string("Cache-Control", "no-store"))
                .andExpect(jsonPath("$.data.records[0].publisherId").value("u1"))
                .andExpect(jsonPath("$.data.records[0].lifecycle").value("draft"))
                .andExpect(jsonPath("$.data.records[0].moderationStatus").value("DRAFT"))
                .andExpect(jsonPath("$.data.totalDownloadCount").doesNotExist());
        var order = org.mockito.Mockito.inOrder(principals, permissions, market);
        order.verify(principals).resolve("Bearer draft-token"); order.verify(permissions).require(user, RolePermissions.ASSET_VIEW);
        order.verify(market).list(eq(user), any()); then(market).should(never()).list(any(MarketAssetQuery.class));
    }

    /** 群组密钥不能借创建者或附带用户ID查询个人草稿。 */
    @Test void draftRejectsGroupIdentityWithoutReading() throws Exception {
        given(principals.resolve("Bearer group-key")).willReturn(new ArtifactPrincipal(null, "g1", ConsumerType.APP, "u1"));
        mvc.perform(get("/api/v1/assets").param("lifecycle", "draft").header("Authorization", "Bearer group-key"))
                .andExpect(status().isForbidden()).andExpect(jsonPath("$.code").value(10003));
        then(market).shouldHaveNoInteractions(); then(permissions).shouldHaveNoInteractions();
    }

    /** 有效用户缺少既有asset.view权限时返回403，不能先执行草稿查询或计数。 */
    @Test void draftPermissionFailureStopsBeforeQuery() throws Exception {
        willThrow(new BizException(CommonErrorCode.FORBIDDEN)).given(permissions).require(user, RolePermissions.ASSET_VIEW);
        mvc.perform(get("/api/v1/assets").param("lifecycle", "draft").header("Authorization", "Bearer draft-token"))
                .andExpect(status().isForbidden()).andExpect(jsonPath("$.code").value(10003));
        then(market).shouldHaveNoInteractions();
    }

    /** 匿名开放不放宽参数白名单，也不允许查询下架或废弃资产。 */
    @Test void invalidParametersAre400Not500() throws Exception {
        for (String[] input : List.of(new String[]{"assetType", "unknown"}, new String[]{"sort", "update_time DESC; DROP TABLE"},
                new String[]{"keyword", "x".repeat(513)}, new String[]{"categoryId", " "}, new String[]{"tags", " "},
                new String[]{"publisherName", "x".repeat(129)},
                new String[]{"pageNum", "not-number"}, new String[]{"tags", "x".repeat(65)}, new String[]{"lifecycle", "0"},
                new String[]{"lifecycle", "offline"}, new String[]{"lifecycle", ""})) {
            mvc.perform(get("/api/v1/assets").param(input[0], input[1])).andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value(10001));
        }
        then(market).shouldHaveNoInteractions();
    }

    /** 废弃管理分支必须登录，仍使用同一个公开路由但不会按匿名查询。 */
    @Test void deprecatedRequiresLoginAndManagementPermission() throws Exception {
        mvc.perform(get("/api/v1/assets").param("lifecycle", "deprecated"))
                .andExpect(status().isUnauthorized()).andExpect(jsonPath("$.code").value(10002));
        given(market.list(eq(user), any())).willReturn(new MarketAssetPage(List.of(), 0, 1, 10, false, MarketTotalScope.DATABASE));
        mvc.perform(get("/api/v1/assets").param("lifecycle", "deprecated").param("keyword", "SQL")
                        .header("Authorization", "Bearer draft-token"))
                .andExpect(status().isOk());
        then(permissions).should().require(user, RolePermissions.ASSET_MANAGE_OWN);
        then(market).should().list(eq(user), argThat(MarketAssetQuery::isDeprecated));
        then(market).should(never()).list(any(MarketAssetQuery.class));
    }

    /** 非法令牌和群组密钥不能利用公开列表Filter的回退读取废弃资产，相关度排序不开放。 */
    @Test void deprecatedRejectsInvalidIdentityAndRelevanceSort() throws Exception {
        given(principals.resolve("Bearer bad")).willThrow(new BizException(CommonErrorCode.UNAUTHORIZED));
        mvc.perform(get("/api/v1/assets").param("lifecycle", "deprecated").header("Authorization", "Bearer bad"))
                .andExpect(status().isUnauthorized());
        given(principals.resolve("Bearer group")).willReturn(new ArtifactPrincipal(null, "g", ConsumerType.APP, "owner"));
        mvc.perform(get("/api/v1/assets").param("lifecycle", "deprecated").header("Authorization", "Bearer group"))
                .andExpect(status().isForbidden());
        mvc.perform(get("/api/v1/assets").param("lifecycle", "deprecated").param("sort", "relevance"))
                .andExpect(status().isBadRequest());
        then(market).shouldHaveNoInteractions();
    }

    /** 公开卡片遵循公共日期及枚举规则，响应不暴露对象路径或旧type字段。 */
    @Test void serializesPublicCardWithGlobalDateAndEnumRules() throws Exception {
        var time = LocalDateTime.of(2026, 12, 19, 10, 0);
        var card = new MarketAssetCard("10001", "sql-reviewer", "SQL审核助手", null, AssetType.SKILL, "c1", null,
                List.of("SQL"), "u1", null, "20001", "1.0.0", time, time, Lifecycle.PUBLISHED, ModerationStatus.APPROVED);
        given(market.list(any())).willReturn(new MarketAssetPage(List.of(card), 1, 1, 10, false, MarketTotalScope.DATABASE));
        mvc.perform(get("/api/v1/assets")).andExpect(status().isOk()).andExpect(jsonPath("$.data.records[0].assetType").value("skill"))
                .andExpect(jsonPath("$.data.records[0].versionId").value("20001"))
                .andExpect(jsonPath("$.data.records[0].lifecycle").value("published"))
                .andExpect(jsonPath("$.data.records[0].moderationStatus").value("APPROVED"))
                .andExpect(jsonPath("$.data.records[0].createTime").value("2026-12-19 10:00:00"))
                .andExpect(jsonPath("$.data.records[0].description").value(org.hamcrest.Matchers.nullValue()))
                .andExpect(jsonPath("$.data.records[0].objectKey").doesNotExist()).andExpect(jsonPath("$.data.records[0].type").doesNotExist());
    }

    /** 移除全局下载计数后，列表响应不再序列化该字段，资产分页仍保持原有协议。 */
    @Test void removedGlobalDownloadCountIsAbsentFromListResponse() throws Exception {
        given(market.list(any())).willReturn(new MarketAssetPage(List.of(), 0, 3, 50, false, MarketTotalScope.DATABASE));
        mvc.perform(get("/api/v1/assets").param("pageNum", "3").param("pageSize", "50"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.data.records").isEmpty())
                .andExpect(jsonPath("$.data.total").value(0)).andExpect(jsonPath("$.data.pageNum").value(3))
                .andExpect(jsonPath("$.data.totalDownloadCount").doesNotExist());
    }

    /** 列表依赖不可用时仍返回公共错误，匿名访问不把失败伪装成成功空列表。 */
    @Test void preservesBusinessFailureResponse() throws Exception {
        given(market.list(any())).willThrow(new BizException(CommonErrorCode.SERVICE_UNAVAILABLE));
        mvc.perform(get("/api/v1/assets")).andExpect(status().isServiceUnavailable()).andExpect(jsonPath("$.code").value(10009));
    }
}
