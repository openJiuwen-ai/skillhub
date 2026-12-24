package com.openjiuwen.marketplace.controller;

import com.openjiuwen.marketplace.lifecycle.*;
import com.openjiuwen.common.enums.PublishResult;
import com.openjiuwen.common.enums.ConsumerType;
import com.openjiuwen.common.error.*;
import com.openjiuwen.common.json.JacksonConfig;
import com.openjiuwen.common.security.ArtifactPrincipal;
import com.openjiuwen.common.security.ArtifactPrincipalResolver;
import com.openjiuwen.common.web.*;
import org.junit.jupiter.api.*;
import org.springframework.http.MediaType;
import org.springframework.http.converter.json.*;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.servlet.config.annotation.PathMatchConfigurer;
import org.springframework.web.servlet.mvc.method.annotation.RequestMappingHandlerMapping;
import static org.assertj.core.api.Assertions.*;
import static org.mockito.BDDMockito.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

/** 使用公共前缀、JSON和异常处理检查版本管理契约，不连接开发数据库。 */
class VersionLifecycleControllerTest {
    private final ArtifactPrincipalResolver principals = mock(ArtifactPrincipalResolver.class);
    private final VersionLifecycleService lifecycle = mock(VersionLifecycleService.class);
    private final ArtifactPrincipal principal = new ArtifactPrincipal("owner", null, ConsumerType.USER, "owner");
    private MockMvc mvc;

    /** 保持生产前缀和序列化规则，确保空有效版本也明确返回null。 */
    @BeforeEach void setup() {
        var paths = new PathMatchConfigurer() {
            public java.util.Map<String,java.util.function.Predicate<Class<?>>> prefixes() { return getPathPrefixes(); }
        };
        new WebMvcConfig().configurePathMatch(paths);
        var json = Jackson2ObjectMapperBuilder.json(); new JacksonConfig().skillHubJackson2ObjectMapperBuilderCustomizer().customize(json);
        mvc = MockMvcBuilders.standaloneSetup(new VersionLifecycleController(principals, lifecycle)).setControllerAdvice(new GlobalExceptionHandler())
                .setMessageConverters(new MappingJackson2HttpMessageConverter(json.build()))
                .setCustomHandlerMapping(() -> { var mapping = new RequestMappingHandlerMapping(); mapping.setPathPrefixes(paths.prefixes()); return mapping; }).build();
    }

    /** 配置统一解析器的可信用户结果，不从HTTP字段取得角色或操作者。 */
    private void login() { given(principals.resolve("Bearer user-token")).willReturn(principal); }

    /** 客户端不能通过额外字段指定操作者、角色、审核状态或数据库发布结果。 */
    @Test void loggedInEntryUsesTrustedOperatorAndOnlyVersionIdAndAction() throws Exception {
        login();
        given(lifecycle.change(eq(principal), any())).willAnswer(call -> {
            VersionLifecycleRequest request = call.getArgument(1);
            assertThat(request.versionId()).isEqualTo("v2"); assertThat(request.status()).isEqualTo(VersionLifecycleStatus.OFFLINE);
            return new VersionLifecycleResponse("a1", "v2", "1.1.0", PublishResult.OFFLINE, "v1", "1.0.0", true);
        });
        mvc.perform(post("/api/v1/assets/version/lifecycle").contentType(MediaType.APPLICATION_JSON)
                .header("Authorization", "Bearer user-token")
                .content("{\"versionId\":\"v2\",\"status\":\"offline\",\"operatorId\":\"forged\",\"role\":\"SYSTEM_ADMIN\",\"publishResult\":\"success\"}"))
                .andExpect(status().isOk()).andExpect(header().string("Cache-Control", "no-store"))
                .andExpect(jsonPath("$.data.publishResult").value("offline")).andExpect(jsonPath("$.data.effectiveVersionId").value("v1"))
                .andExpect(jsonPath("$.data.changed").value(true)).andExpect(jsonPath("$.data.filePath").doesNotExist());
        then(lifecycle).should().change(eq(principal), any());
    }

    /** 恢复请求使用published；响应必须使用success，并保留为空的有效版本字段。 */
    @Test void restoreAndRepeatedActionHaveCorrectWireValues() throws Exception {
        login();
        given(lifecycle.change(eq(principal), any())).willAnswer(call -> {
            VersionLifecycleRequest request = call.getArgument(1);
            assertThat(request.status().targetResult()).isEqualTo(PublishResult.SUCCESS);
            return new VersionLifecycleResponse("a1", "v1", "1.0.0", PublishResult.SUCCESS, null, null, false);
        });
        mvc.perform(post("/api/v1/assets/version/lifecycle").contentType(MediaType.APPLICATION_JSON)
                .header("Authorization", "Bearer user-token").content("{\"versionId\":\"v1\",\"status\":\"published\"}"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.data.publishResult").value("success"))
                .andExpect(jsonPath("$.data.changed").value(false))
                .andExpect(content().string(org.hamcrest.Matchers.containsString("\"effectiveVersionId\":null")));
    }

    /** 缺失、超长、错误动作及损坏JSON均在业务执行前返回400。 */
    @Test void invalidJsonOrFieldsNeverReachService() throws Exception {
        for (String body : new String[]{"{}", "{\"versionId\":\"v1\"}", "{\"status\":\"offline\"}",
                "{\"versionId\":\"  \",\"status\":\"offline\"}", "{\"versionId\":\"v1\",\"status\":null}",
                "{\"versionId\":\"v1\",\"status\":\"success\"}", "{\"versionId\":\"v1\",\"status\":\"OFFLINE\"}",
                "{\"versionId\":\"" + "a".repeat(51) + "\",\"status\":\"offline\"}", "{"}) {
            mvc.perform(post("/api/v1/assets/version/lifecycle").contentType(MediaType.APPLICATION_JSON).content(body))
                    .andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value(10001));
        }
        then(lifecycle).shouldHaveNoInteractions();
    }

    /** 作者或管理员权限不足以及资源和状态异常使用既有公共错误码。 */
    @Test void businessFailuresUsePublicErrorFormat() throws Exception {
        login();
        given(lifecycle.change(eq(principal), any())).willThrow(new BizException(CommonErrorCode.FORBIDDEN))
                .willThrow(new BizException(CommonErrorCode.NOT_FOUND))
                .willThrow(new BizException(CommonErrorCode.CONFLICT)).willThrow(new BizException(CommonErrorCode.ASSET_OFFLINE));
        for (int[] expected : new int[][]{{403,10003}, {404,10004}, {409,10005}, {410,10012}}) {
            mvc.perform(post("/api/v1/assets/version/lifecycle").contentType(MediaType.APPLICATION_JSON)
                    .header("Authorization", "Bearer user-token")
                    .content("{\"versionId\":\"v1\",\"status\":\"offline\"}"))
                    .andExpect(status().is(expected[0])).andExpect(jsonPath("$.code").value(expected[1]));
        }
    }

    /** 登录缺失时不进入版本读取和状态变更编排。 */
    @Test void missingLoginNeverReachesLifecycle() throws Exception {
        given(principals.resolve(null)).willReturn(ArtifactPrincipal.anonymous());
        mvc.perform(post("/api/v1/assets/version/lifecycle").contentType(MediaType.APPLICATION_JSON)
                        .content("{\"versionId\":\"v1\",\"status\":\"offline\"}"))
                .andExpect(status().isUnauthorized()).andExpect(jsonPath("$.code").value(10002));
        then(lifecycle).shouldHaveNoInteractions();
    }

    /** 群组密钥不能借用创建者身份执行资产管理。 */
    @Test void groupKeyCannotActAsOperator() throws Exception {
        given(principals.resolve("Bearer group-key")).willReturn(new ArtifactPrincipal(null, "g", ConsumerType.APP, "owner"));
        mvc.perform(post("/api/v1/assets/version/lifecycle").contentType(MediaType.APPLICATION_JSON)
                        .header("Authorization", "Bearer group-key").content("{\"versionId\":\"v1\",\"status\":\"offline\"}"))
                .andExpect(status().isForbidden()).andExpect(jsonPath("$.code").value(10003));
        then(lifecycle).shouldHaveNoInteractions();
    }

    /** 过期、停用或无效凭据按统一协议拒绝，不能回退匿名操作者。 */
    @Test void invalidIdentityNeverReachesLifecycle() throws Exception {
        for (String credential : java.util.List.of("Bearer invalid-token", "Bearer expired-token", "Bearer disabled-user-token", "Basic invalid")) {
            given(principals.resolve(credential)).willThrow(new BizException(CommonErrorCode.UNAUTHORIZED));
            mvc.perform(post("/api/v1/assets/version/lifecycle").contentType(MediaType.APPLICATION_JSON)
                            .header("Authorization", credential).content("{\"versionId\":\"v1\",\"status\":\"offline\"}"))
                    .andExpect(status().isUnauthorized()).andExpect(jsonPath("$.code").value(10002));
        }
        then(lifecycle).shouldHaveNoInteractions();
    }
}
