package com.openjiuwen.marketplace.controller;

import com.openjiuwen.marketplace.lifecycle.*;
import com.openjiuwen.common.enums.ConsumerType;
import com.openjiuwen.common.error.*;
import com.openjiuwen.common.json.JacksonConfig;
import com.openjiuwen.common.security.*;
import com.openjiuwen.common.web.*;
import org.junit.jupiter.api.*;
import org.springframework.http.MediaType;
import org.springframework.http.converter.json.*;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.servlet.config.annotation.PathMatchConfigurer;
import org.springframework.web.servlet.mvc.method.annotation.RequestMappingHandlerMapping;
import java.time.LocalDateTime;
import static org.assertj.core.api.Assertions.*;
import static org.mockito.BDDMockito.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

/** 删除HTTP契约使用生产前缀、鉴权入口、校验、序列化和统一错误格式。 */
class VersionDeleteControllerTest {
    private final ArtifactPrincipalResolver principals = mock(ArtifactPrincipalResolver.class);
    private final VersionDeleteService deletion = mock(VersionDeleteService.class);
    private final ArtifactPrincipal principal = new ArtifactPrincipal("owner", null, ConsumerType.USER, "owner");
    private MockMvc mvc;

    /** 不启动真实数据库或对象存储。 */
    @BeforeEach void setup() {
        var paths = new PathMatchConfigurer() { public java.util.Map<String,java.util.function.Predicate<Class<?>>> prefixes() { return getPathPrefixes(); } };
        new WebMvcConfig().configurePathMatch(paths);
        var json = Jackson2ObjectMapperBuilder.json(); new JacksonConfig().skillHubJackson2ObjectMapperBuilderCustomizer().customize(json);
        mvc = MockMvcBuilders.standaloneSetup(new VersionDeleteController(principals, deletion)).setControllerAdvice(new GlobalExceptionHandler())
                .setMessageConverters(new MappingJackson2HttpMessageConverter(json.build()))
                .setCustomHandlerMapping(() -> { var mapping = new RequestMappingHandlerMapping(); mapping.setPathPrefixes(paths.prefixes()); return mapping; }).build();
    }

    /** 仅从统一解析器取得可信主体，客户端身份、角色和对象Key均不进入删除命令。 */
    @Test void deletesWithTrustedLoginAndReturnsScheduledCleanup() throws Exception {
        login();
        given(deletion.delete(eq(principal), any())).willAnswer(call -> {
            VersionDeleteRequest request = call.getArgument(1); assertThat(request.versionId()).isEqualTo("v1"); assertThat(request.confirmDeleteAsset()).isNull();
            return new VersionDeleteResponse("a", "v1", "1.0.0", false, "v0", "0.9.0", true, LocalDateTime.of(2026,12,27,8,0));
        });
        mvc.perform(post("/api/v1/assets/version/delete").contentType(MediaType.APPLICATION_JSON).header("Authorization", "Bearer user-token")
                .content("{\"versionId\":\"v1\",\"operatorId\":\"forged\",\"role\":\"SYSTEM_ADMIN\",\"filePath\":\"other\"}"))
                .andExpect(status().isOk()).andExpect(header().string("Cache-Control", "no-store"))
                .andExpect(jsonPath("$.data.assetDeleted").value(false)).andExpect(jsonPath("$.data.effectiveVersionId").value("v0"))
                .andExpect(jsonPath("$.data.objectCleanupAfter").value("2026-12-27 08:00:00"))
                .andExpect(jsonPath("$.data.objectCleanupScheduled").value(true)).andExpect(jsonPath("$.data.filePath").doesNotExist());
        then(deletion).should().delete(eq(principal), any());
    }

    /** 最后版本确认标记单独传递，响应保留为空的有效版本。 */
    @Test void confirmsAssetDeletionWithTrustedPrincipal() throws Exception {
        login();
        given(deletion.delete(eq(principal), any())).willAnswer(call -> {
            VersionDeleteRequest request = call.getArgument(1); assertThat(request.confirmDeleteAsset()).isTrue();
            return new VersionDeleteResponse("a", "v1", "1.0.0", true, null, null, true, LocalDateTime.of(2026,12,27,8,0));
        });
        mvc.perform(post("/api/v1/assets/version/delete").contentType(MediaType.APPLICATION_JSON).header("Authorization", "Bearer user-token")
                .content("{\"versionId\":\"v1\",\"confirmDeleteAsset\":true}"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.data.assetDeleted").value(true))
                .andExpect(content().string(org.hamcrest.Matchers.containsString("\"effectiveVersionId\":null")));
    }

    /** 缺少登录身份时不进入业务删除。 */
    @Test void missingLoginIsRejectedBeforeDeletion() throws Exception {
        given(principals.resolve(null)).willReturn(ArtifactPrincipal.anonymous());
        mvc.perform(post("/api/v1/assets/version/delete").contentType(MediaType.APPLICATION_JSON).content("{\"versionId\":\"v1\"}"))
                .andExpect(status().isUnauthorized()).andExpect(jsonPath("$.code").value(10002));
        then(deletion).shouldHaveNoInteractions();
    }

    /** 群组访问密钥不能替代用户登录，即使其创建人是作者也无权执行人工删除。 */
    @Test void groupKeyCannotActAsLoggedInUser() throws Exception {
        given(principals.resolve("Bearer group-key")).willReturn(new ArtifactPrincipal(null, "g", ConsumerType.APP, "owner"));
        mvc.perform(post("/api/v1/assets/version/delete").contentType(MediaType.APPLICATION_JSON).header("Authorization", "Bearer group-key")
                .content("{\"versionId\":\"v1\",\"confirmDeleteAsset\":true}"))
                .andExpect(status().isForbidden()).andExpect(jsonPath("$.code").value(10003));
        then(deletion).shouldHaveNoInteractions();
    }

    /** 令牌失效、账号停用或认证格式不合法时，复用解析器的401结果，不能回退匿名删除。 */
    @Test void invalidCredentialsAreRejectedBeforeDeletion() throws Exception {
        for (String authorization : new String[]{"Bearer invalid", "Bearer expired", "Bearer disabled", "Basic invalid"}) {
            given(principals.resolve(authorization)).willThrow(new BizException(CommonErrorCode.UNAUTHORIZED));
            mvc.perform(post("/api/v1/assets/version/delete").contentType(MediaType.APPLICATION_JSON).header("Authorization", authorization)
                    .content("{\"versionId\":\"v1\"}"))
                    .andExpect(status().isUnauthorized()).andExpect(jsonPath("$.code").value(10002));
        }
        then(deletion).shouldHaveNoInteractions();
    }

    /** 缺失版本、空ID和超长ID在任何删除动作前被拒绝。 */
    @Test void invalidRequestsAreRejectedBeforeService() throws Exception {
        for (String body : new String[]{"{}", "{\"versionId\":\" \"}", "{\"versionId\":null}", "{\"versionId\":\"" + "a".repeat(51) + "\"}", "{"}) {
            mvc.perform(post("/api/v1/assets/version/delete").contentType(MediaType.APPLICATION_JSON).content(body))
                    .andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value(10001));
        }
        then(deletion).shouldHaveNoInteractions();
    }

    /** 公共错误码区分无权限、不存在、未确认或忙碌，以及队列不可用。 */
    @Test void publicErrorsRemainDistinct() throws Exception {
        login();
        given(deletion.delete(eq(principal), any())).willThrow(new BizException(CommonErrorCode.FORBIDDEN))
                .willThrow(new BizException(CommonErrorCode.NOT_FOUND)).willThrow(new BizException(CommonErrorCode.CONFLICT))
                .willThrow(new BizException(CommonErrorCode.SERVICE_UNAVAILABLE));
        for (int[] expected : new int[][]{{403,10003},{404,10004},{409,10005},{503,10009}}) {
            mvc.perform(post("/api/v1/assets/version/delete").contentType(MediaType.APPLICATION_JSON).header("Authorization", "Bearer user-token")
                    .content("{\"versionId\":\"v1\"}"))
                    .andExpect(status().is(expected[0])).andExpect(jsonPath("$.code").value(expected[1]));
        }
    }

    /** 统一解析器返回已验证用户；不模拟请求中自行声明的角色。 */
    private void login() { given(principals.resolve("Bearer user-token")).willReturn(principal); }
}
