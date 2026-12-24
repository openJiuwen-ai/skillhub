package com.openjiuwen.marketplace.controller;

import com.openjiuwen.marketplace.lifecycle.*;
import com.openjiuwen.common.enums.Lifecycle;
import com.openjiuwen.common.enums.ConsumerType;
import com.openjiuwen.common.error.*;
import com.openjiuwen.common.json.JacksonConfig;
import com.openjiuwen.common.security.*;
import com.openjiuwen.common.web.*;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType;
import org.springframework.http.converter.json.*;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.servlet.config.annotation.PathMatchConfigurer;
import org.springframework.web.servlet.mvc.method.annotation.RequestMappingHandlerMapping;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.BDDMockito.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

/** 检查资产生命周期接口的公共前缀、枚举编码、登录入口及错误响应，不连接开发环境。 */
class AssetLifecycleControllerTest {
    private final ArtifactPrincipalResolver principals = mock(ArtifactPrincipalResolver.class);
    private final AssetLifecycleService lifecycle = mock(AssetLifecycleService.class);
    private final ArtifactPrincipal principal = new ArtifactPrincipal("owner", null, ConsumerType.USER, "owner");
    private MockMvc mvc;

    /** 使用生产JSON、路径前缀及异常处理，确保测试请求地址与启动服务一致。 */
    @BeforeEach void setup() {
        var paths = new PathMatchConfigurer() {
            public java.util.Map<String,java.util.function.Predicate<Class<?>>> prefixes() { return getPathPrefixes(); }
        };
        new WebMvcConfig().configurePathMatch(paths);
        var json = Jackson2ObjectMapperBuilder.json();
        new JacksonConfig().skillHubJackson2ObjectMapperBuilderCustomizer().customize(json);
        mvc = MockMvcBuilders.standaloneSetup(new AssetLifecycleController(principals, lifecycle))
                .setControllerAdvice(new GlobalExceptionHandler())
                .setMessageConverters(new MappingJackson2HttpMessageConverter(json.build()))
                .setCustomHandlerMapping(() -> {
                    var mapping = new RequestMappingHandlerMapping(); mapping.setPathPrefixes(paths.prefixes()); return mapping;
                }).build();
    }

    /** 可信主体只来自统一解析器，客户端额外传入身份、角色或版本状态不会成为可信字段。 */
    @Test void loginEntryAcceptsOnlyAssetIdAndAction() throws Exception {
        login();
        given(lifecycle.change(eq(principal), any())).willAnswer(call -> {
            AssetLifecycleRequest request = call.getArgument(1);
            assertThat(request.assetId()).isEqualTo("a1"); assertThat(request.status()).isEqualTo(AssetLifecycleStatus.OFFLINE);
            return new AssetLifecycleResponse("a1", Lifecycle.PUBLISHED, Lifecycle.OFFLINE, null, null, true);
        });
        mvc.perform(post("/api/v1/assets/lifecycle").contentType(MediaType.APPLICATION_JSON)
                .header("Authorization", "Bearer user-token")
                .content("{\"assetId\":\"a1\",\"status\":\"offline\",\"operatorId\":\"forged\",\"role\":\"SYSTEM_ADMIN\",\"publishResult\":\"success\"}"))
                .andExpect(status().isOk()).andExpect(header().string("Cache-Control", "no-store"))
                .andExpect(jsonPath("$.code").value(200)).andExpect(jsonPath("$.data.lifecycle").value("offline"))
                .andExpect(jsonPath("$.data.previousLifecycle").value("published"))
                .andExpect(jsonPath("$.data.changed").value(true))
                .andExpect(content().string(org.hamcrest.Matchers.containsString("\"effectiveVersionId\":null")))
                .andExpect(jsonPath("$.data.filePath").doesNotExist());
        then(lifecycle).should().change(eq(principal), any());
    }

    /** 恢复及废弃使用公共字符串编码，响应保持有效版本和幂等标记，不返回数据库实体。 */
    @Test void restoreAndDeprecateUseExpectedWireValues() throws Exception {
        login();
        given(lifecycle.change(eq(principal), any())).willAnswer(call -> {
            AssetLifecycleRequest request = call.getArgument(1);
            var target = request.status().getTargetLifecycle();
            return new AssetLifecycleResponse("a1", target, target, target == Lifecycle.PUBLISHED ? "v1" : null,
                    target == Lifecycle.PUBLISHED ? "1.0.0" : null, false);
        });
        for (String action : new String[]{"published", "deprecated"}) {
            mvc.perform(post("/api/v1/assets/lifecycle").contentType(MediaType.APPLICATION_JSON)
                    .header("Authorization", "Bearer user-token")
                    .content("{\"assetId\":\"a1\",\"status\":\"" + action + "\"}"))
                    .andExpect(status().isOk()).andExpect(jsonPath("$.data.lifecycle").value(action))
                    .andExpect(jsonPath("$.data.changed").value(false));
        }
    }

    /** 未登录时不能进入状态变更业务。 */
    @Test void missingLoginIsRejectedBeforeService() throws Exception {
        given(principals.resolve(null)).willReturn(ArtifactPrincipal.anonymous());
        mvc.perform(post("/api/v1/assets/lifecycle").contentType(MediaType.APPLICATION_JSON)
                .content("{\"assetId\":\"a1\",\"status\":\"offline\"}"))
                .andExpect(status().isUnauthorized()).andExpect(jsonPath("$.code").value(10002));
        then(lifecycle).shouldHaveNoInteractions();
    }

    /** 群组访问密钥不能替代用户身份执行资产管理。 */
    @Test void groupKeyCannotManageAssetLifecycle() throws Exception {
        given(principals.resolve("Bearer group-key")).willReturn(new ArtifactPrincipal(null, "g", ConsumerType.APP, "owner"));
        mvc.perform(post("/api/v1/assets/lifecycle").contentType(MediaType.APPLICATION_JSON).header("Authorization", "Bearer group-key")
                .content("{\"assetId\":\"a1\",\"status\":\"deprecated\"}"))
                .andExpect(status().isForbidden()).andExpect(jsonPath("$.code").value(10003));
        then(lifecycle).shouldHaveNoInteractions();
    }

    /** 令牌无效、过期、账号停用或认证格式错误时沿用解析器401结果，不降级匿名执行。 */
    @Test void invalidCredentialsAreRejectedBeforeService() throws Exception {
        for (String authorization : new String[]{"Bearer invalid", "Bearer expired", "Bearer disabled", "Basic invalid"}) {
            given(principals.resolve(authorization)).willThrow(new BizException(CommonErrorCode.UNAUTHORIZED));
            mvc.perform(post("/api/v1/assets/lifecycle").contentType(MediaType.APPLICATION_JSON).header("Authorization", authorization)
                    .content("{\"assetId\":\"a1\",\"status\":\"offline\"}"))
                    .andExpect(status().isUnauthorized()).andExpect(jsonPath("$.code").value(10002));
        }
        then(lifecycle).shouldHaveNoInteractions();
    }

    /** 缺失、空白、超长、草稿动作及损坏JSON均在调用业务之前被公共校验拒绝。 */
    @Test void invalidFieldsDoNotReachService() throws Exception {
        for (String body : new String[]{"{}", "{\"assetId\":\"a1\"}", "{\"status\":\"offline\"}",
                "{\"assetId\":\"  \",\"status\":\"offline\"}", "{\"assetId\":\"a1\",\"status\":null}",
                "{\"assetId\":\"a1\",\"status\":\"draft\"}", "{\"assetId\":\"a1\",\"status\":\"OFFLINE\"}",
                "{\"assetId\":\"a1\",\"status\":\"success\"}",
                "{\"assetId\":\"" + "a".repeat(51) + "\",\"status\":\"offline\"}", "{"}) {
            mvc.perform(post("/api/v1/assets/lifecycle").contentType(MediaType.APPLICATION_JSON).content(body))
                    .andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value(10001));
        }
        then(lifecycle).shouldHaveNoInteractions();
    }

    /** 无权限、不存在、状态冲突及审计失败保持对应HTTP状态，不能包装成成功200。 */
    @Test void businessFailuresUsePublicErrorCodes() throws Exception {
        login();
        given(lifecycle.change(eq(principal), any())).willThrow(new BizException(CommonErrorCode.FORBIDDEN))
                .willThrow(new BizException(CommonErrorCode.NOT_FOUND))
                .willThrow(new BizException(CommonErrorCode.CONFLICT)).willThrow(new BizException(CommonErrorCode.INTERNAL_ERROR));
        for (int[] expected : new int[][]{{403,10003}, {404,10004}, {409,10005}, {500,10008}}) {
            mvc.perform(post("/api/v1/assets/lifecycle").contentType(MediaType.APPLICATION_JSON)
                    .header("Authorization", "Bearer user-token")
                    .content("{\"assetId\":\"a1\",\"status\":\"offline\"}"))
                    .andExpect(status().is(expected[0])).andExpect(jsonPath("$.code").value(expected[1]));
        }
    }

    /** 使用统一解析器返回的已验证用户，不在请求中指定角色。 */
    private void login() { given(principals.resolve("Bearer user-token")).willReturn(principal); }
}
