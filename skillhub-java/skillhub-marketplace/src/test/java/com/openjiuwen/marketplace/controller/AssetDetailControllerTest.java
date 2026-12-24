package com.openjiuwen.marketplace.controller;

import com.openjiuwen.marketplace.detail.*;
import com.openjiuwen.common.enums.*;
import com.openjiuwen.common.error.*;
import com.openjiuwen.common.json.JacksonConfig;
import com.openjiuwen.common.result.PageResult;
import com.openjiuwen.common.security.*;
import com.openjiuwen.common.web.*;
import org.junit.jupiter.api.*;
import org.springframework.format.support.DefaultFormattingConversionService;
import org.springframework.http.converter.json.*;
import org.springframework.test.web.servlet.*;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.servlet.config.annotation.PathMatchConfigurer;
import org.springframework.web.servlet.mvc.method.annotation.RequestMappingHandlerMapping;
import java.time.LocalDateTime;
import java.util.List;
import static org.assertj.core.api.Assertions.*;
import static org.mockito.BDDMockito.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

/** 使用真实公共MVC验证详情及版本列表的用户登录、资源范围、安全投影和分页契约。 */
class AssetDetailControllerTest {
    private final ArtifactPrincipalResolver principals=mock(ArtifactPrincipalResolver.class);
    private final AssetDetailQueryService queries=mock(AssetDetailQueryService.class);
    private MockMvc mvc;
    /** 加载生产路径前缀、枚举转换及全局序列化规则。 */
    @BeforeEach void setup() {
        var web=new WebMvcConfig();var paths=new PathMatchConfigurer() {
            /** 暴露生产前缀配置供测试读取。 */
            public java.util.Map<String,java.util.function.Predicate<Class<?>>> prefixes() {return getPathPrefixes();}
        };web.configurePathMatch(paths);var conversion=new DefaultFormattingConversionService();web.addFormatters(conversion);
        var json=Jackson2ObjectMapperBuilder.json();new JacksonConfig().skillHubJackson2ObjectMapperBuilderCustomizer().customize(json);
        mvc=MockMvcBuilders.standaloneSetup(new AssetDetailController(principals,queries)).setControllerAdvice(new GlobalExceptionHandler())
                .setMessageConverters(new MappingJackson2HttpMessageConverter(json.build())).setConversionService(conversion)
                .setCustomHandlerMapping(()->{var mapping=new RequestMappingHandlerMapping();mapping.setPathPrefixes(paths.prefixes());return mapping;}).build();
    }
    /** 标准版本投影，不包含任何对象Key。 */
    private AssetVersionView version() {return new AssetVersionView("20001","1.0.0","初始版本",ModerationStatus.APPROVED,
            PublishResult.SUCCESS,1024,"a".repeat(64),LocalDateTime.of(2026,12,19,10,0),true);}
    @Test @DisplayName("登录用户查询详情采用公共枚举和日期格式且不泄漏内部字段")
    void loggedInDetailAndSafeJson() throws Exception {
        var principal=new ArtifactPrincipal("viewer",null,ConsumerType.USER,"viewer");
        given(principals.resolve("Bearer user-token")).willReturn(principal);
        var info=new AssetDetailResponse.AssetInfo("10001","sql-reviewer","SQL审核助手",null,AssetType.SKILL,"c1","开发",List.of("SQL"),
                "u1","作者",Visibility.PUBLIC,Lifecycle.PUBLISHED,LocalDateTime.of(2026,12,19,10,0),null);
        given(queries.detail(principal,"10001")).willReturn(new AssetDetailResponse(info,version(),version(),
                new AssetDetailResponse.ReadPermissions(true,true,true,false,false),new AssetDetailResponse.Statistics(0,0,0,null,0,0),
                new AssetDetailResponse.CurrentUser(true,false,false,false)));
        mvc.perform(get("/api/v1/assets/10001").header("Authorization","Bearer user-token")
                        .param("userId","owner").param("role","SYSTEM_ADMIN"))
                .andExpect(status().isOk()).andExpect(header().string("Cache-Control","no-store"))
                .andExpect(jsonPath("$.code").value(200)).andExpect(jsonPath("$.data.asset.assetType").value("skill"))
                .andExpect(jsonPath("$.data.effectiveVersion.isEffective").value(true)).andExpect(jsonPath("$.data.effectiveVersion.size").value(1024))
                .andExpect(jsonPath("$.data.effectiveVersion.createTime").value("2026-12-19 10:00:00"))
                .andExpect(jsonPath("$.data.effectiveVersion.filePath").doesNotExist())
                .andExpect(jsonPath("$.data.currentUser.loggedIn").value(true))
                .andExpect(jsonPath("$.data.permissions.canViewAllVersions").value(false))
                .andExpect(jsonPath("$.data.permissions.canPlayground").value(false));
        then(queries).should().detail(principal,"10001");
    }
    @Test @DisplayName("登录用户版本列表采用公共分页结构，HTTP角色参数不改变可信主体")
    void versionPageUsesPublicContract() throws Exception {
        var principal=new ArtifactPrincipal("viewer",null,ConsumerType.USER,"viewer");
        given(principals.resolve("Bearer user-token")).willReturn(principal);
        given(queries.versions(eq(principal),eq("10001"),any())).willAnswer(call->{
            AssetVersionPageQuery query=call.getArgument(2);assertThat(query.number()).isEqualTo(2);assertThat(query.size()).isEqualTo(50);
            return PageResult.of(List.of(version()),51,query.number(),query.size());
        });
        mvc.perform(get("/api/v1/assets/10001/versions").param("pageNum","2").param("pageSize","50")
                        .header("Authorization","Bearer user-token").param("role","SYSTEM_ADMIN")
                        .param("includeUnavailable","true").param("userId","owner"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.data.total").value(51)).andExpect(jsonPath("$.data.pages").value(2))
                .andExpect(header().string("Cache-Control","no-store"))
                .andExpect(jsonPath("$.data.records[0].moderationStatus").value("APPROVED"))
                .andExpect(jsonPath("$.data.records[0].filePath").doesNotExist());
        then(queries).should().versions(eq(principal),eq("10001"),any());
    }
    @Test @DisplayName("无效凭据不进入业务查询，不能降级为匿名")
    void invalidCredentialIsRejected() throws Exception {
        given(principals.resolve("Bearer bad")).willThrow(new BizException(CommonErrorCode.UNAUTHORIZED));
        for(String path:List.of("/api/v1/assets/10001","/api/v1/assets/10001/versions")) {
            mvc.perform(get(path).header("Authorization","Bearer bad")).andExpect(status().isUnauthorized()).andExpect(jsonPath("$.code").value(10002));
        }
        then(queries).shouldHaveNoInteractions();
    }
    @Test @DisplayName("资源权限及下架异常沿用统一404和410契约")
    void resourceFailureProtocol() throws Exception {
        var principal=new ArtifactPrincipal("viewer",null,ConsumerType.USER,"viewer");
        given(principals.resolve("Bearer user-token")).willReturn(principal);
        // 用户已登录也必须遵守资源权限及生命周期限制，不能直接获得详情或所有版本。
        for(var failure:List.of(CommonErrorCode.NOT_FOUND,CommonErrorCode.ASSET_OFFLINE)) {
            willThrow(new BizException(failure)).given(queries).detail(principal,"10001");
            willThrow(new BizException(failure)).given(queries).versions(eq(principal),eq("10001"),any());
            mvc.perform(get("/api/v1/assets/10001").header("Authorization","Bearer user-token"))
                    .andExpect(status().is(failure.getHttpStatus().value())).andExpect(jsonPath("$.code").value(failure.getCode()));
            mvc.perform(get("/api/v1/assets/10001/versions").header("Authorization","Bearer user-token"))
                    .andExpect(status().is(failure.getHttpStatus().value())).andExpect(jsonPath("$.code").value(failure.getCode()));
        }
    }

    /** 登录校验先于资源聚合，HTTP用户ID和角色参数不能代替令牌。 */
    @Test @DisplayName("详情未携带令牌返回401且不读取资产或个人状态")
    void detailRequiresLogin() throws Exception {
        given(principals.resolve(null)).willReturn(ArtifactPrincipal.anonymous());
        mvc.perform(get("/api/v1/assets/10001").param("userId","owner").param("role","SYSTEM_ADMIN"))
                .andExpect(status().isUnauthorized()).andExpect(jsonPath("$.code").value(10002))
                .andExpect(jsonPath("$.data").isEmpty());
        then(queries).shouldHaveNoInteractions();
    }

    /** 群组密钥代表消费身份，不能据创建者ID冒充已登录用户查询个人状态。 */
    @Test @DisplayName("详情使用群组密钥返回403且不聚合数据")
    void detailRejectsGroupCredentials() throws Exception {
        given(principals.resolve("Bearer group-key")).willReturn(new ArtifactPrincipal(null,"g",ConsumerType.APP,"owner"));
        mvc.perform(get("/api/v1/assets/10001").header("Authorization","Bearer group-key"))
                .andExpect(status().isForbidden()).andExpect(jsonPath("$.code").value(10003));
        then(queries).shouldHaveNoInteractions();
    }

    /** 复用现有解析器的会话过期、账号停用及请求头格式检查，不自行创建另一套认证规则。 */
    @Test @DisplayName("详情拒绝过期或停用账号凭据并保留401错误码")
    void detailPropagatesInvalidIdentity() throws Exception {
        for(String credential:List.of("Bearer expired-token","Bearer disabled-user-token","Bearer ","Basic invalid")) {
            given(principals.resolve(credential)).willThrow(new BizException(CommonErrorCode.UNAUTHORIZED));
            mvc.perform(get("/api/v1/assets/10001").header("Authorization",credential))
                    .andExpect(status().isUnauthorized()).andExpect(jsonPath("$.code").value(10002));
        }
        then(queries).shouldHaveNoInteractions();
    }

    /** 缺少登录时不查询版本，HTTP角色及用户参数不能替代登录令牌。 */
    @Test @DisplayName("版本列表不带令牌返回401且不进入分页查询")
    void versionsRequireLogin() throws Exception {
        given(principals.resolve(null)).willReturn(ArtifactPrincipal.anonymous());
        mvc.perform(get("/api/v1/assets/10001/versions").param("role","SYSTEM_ADMIN").param("userId","owner"))
                .andExpect(status().isUnauthorized()).andExpect(jsonPath("$.code").value(10002))
                .andExpect(jsonPath("$.data").isEmpty());
        then(queries).shouldHaveNoInteractions();
    }

    /** 群组密钥代表消费主体，不能代替本接口要求的用户登录。 */
    @Test @DisplayName("版本列表使用群组密钥返回403")
    void versionsRejectGroupCredentials() throws Exception {
        given(principals.resolve("Bearer group-key")).willReturn(new ArtifactPrincipal(null,"g",ConsumerType.APP,"owner"));
        mvc.perform(get("/api/v1/assets/10001/versions").header("Authorization","Bearer group-key"))
                .andExpect(status().isForbidden()).andExpect(jsonPath("$.code").value(10003));
        then(queries).shouldHaveNoInteractions();
    }

    /** 直接复用统一解析器的过期、停用及格式错误处理，不降级匿名读取版本。 */
    @Test @DisplayName("版本列表拒绝过期或停用用户的令牌")
    void versionsPropagateInvalidIdentity() throws Exception {
        for(String credential:List.of("Bearer expired-token","Bearer disabled-user-token","Bearer ","Basic invalid")) {
            given(principals.resolve(credential)).willThrow(new BizException(CommonErrorCode.UNAUTHORIZED));
            mvc.perform(get("/api/v1/assets/10001/versions").header("Authorization",credential))
                    .andExpect(status().isUnauthorized()).andExpect(jsonPath("$.code").value(10002));
        }
        then(queries).shouldHaveNoInteractions();
    }

    /** 登录接入不改变默认分页和公共上限，空页仍返回完整分页结构。 */
    @Test @DisplayName("登录后版本列表保留默认分页及单页100条上限")
    void versionsRetainPaginationDefaultsAndLimits() throws Exception {
        var principal=new ArtifactPrincipal("viewer",null,ConsumerType.USER,"viewer");
        given(principals.resolve("Bearer user-token")).willReturn(principal);
        given(queries.versions(eq(principal),eq("10001"),any())).willAnswer(call->{
            AssetVersionPageQuery query=call.getArgument(2);
            return PageResult.of(List.of(),0,query.number(),query.size());
        });
        mvc.perform(get("/api/v1/assets/10001/versions").header("Authorization","Bearer user-token"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.data.pageNum").value(1))
                .andExpect(jsonPath("$.data.pageSize").value(10)).andExpect(jsonPath("$.data.records").isEmpty());
        mvc.perform(get("/api/v1/assets/10001/versions").header("Authorization","Bearer user-token")
                        .param("pageNum","0").param("pageSize","0"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.data.pageNum").value(1))
                .andExpect(jsonPath("$.data.pageSize").value(10));
        mvc.perform(get("/api/v1/assets/10001/versions").header("Authorization","Bearer user-token").param("pageSize","1000"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.data.pageSize").value(100));
    }
    @Test @DisplayName("参数类型或资产ID过长返回400，不暴露内部异常")
    void invalidParametersAre400() throws Exception {
        mvc.perform(get("/api/v1/assets/10001/versions").param("pageNum","not-number"))
                .andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value(10001));
        mvc.perform(get("/api/v1/assets/"+"a".repeat(51))).andExpect(status().isBadRequest());
        then(queries).shouldHaveNoInteractions();
    }
}
