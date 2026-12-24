package com.openjiuwen.marketplace.controller;

import com.openjiuwen.common.enums.ConsumerType;
import com.openjiuwen.common.error.BizException;
import com.openjiuwen.common.error.CommonErrorCode;
import com.openjiuwen.common.json.JacksonConfig;
import com.openjiuwen.common.security.ArtifactPrincipal;
import com.openjiuwen.common.security.ArtifactPrincipalResolver;
import com.openjiuwen.common.web.GlobalExceptionHandler;
import com.openjiuwen.common.web.WebMvcConfig;
import com.openjiuwen.marketplace.lifecycle.AssetDeleteRequest;
import com.openjiuwen.marketplace.lifecycle.AssetDeleteResponse;
import com.openjiuwen.marketplace.lifecycle.VersionDeleteService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType;
import org.springframework.http.converter.json.Jackson2ObjectMapperBuilder;
import org.springframework.http.converter.json.MappingJackson2HttpMessageConverter;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.servlet.config.annotation.PathMatchConfigurer;
import org.springframework.web.servlet.mvc.method.annotation.RequestMappingHandlerMapping;

import java.time.LocalDateTime;
import java.util.List;

import static org.mockito.BDDMockito.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

/** 使用真实MVC和公共JSON配置验证资产整体删除的HTTP契约，不连接数据库或MinIO。 */
class AssetDeleteControllerTest {
    private final ArtifactPrincipalResolver principals = mock(ArtifactPrincipalResolver.class);
    private final VersionDeleteService deletion = mock(VersionDeleteService.class);
    private final ArtifactPrincipal owner = new ArtifactPrincipal("owner", null, ConsumerType.USER, "owner");
    private MockMvc mvc;

    /** 公共配置添加/api/v1，避免单测硬编码重复路径或使用不同的错误响应。 */
    @BeforeEach void setup() {
        var paths = new PathMatchConfigurer() {
            /** 将生产前缀传入独立MVC测试。 */
            public java.util.Map<String, java.util.function.Predicate<Class<?>>> prefixes() { return getPathPrefixes(); }
        };
        new WebMvcConfig().configurePathMatch(paths);
        var json = Jackson2ObjectMapperBuilder.json(); new JacksonConfig().skillHubJackson2ObjectMapperBuilderCustomizer().customize(json);
        mvc = MockMvcBuilders.standaloneSetup(new AssetDeleteController(principals, deletion))
                .setControllerAdvice(new GlobalExceptionHandler()).setMessageConverters(new MappingJackson2HttpMessageConverter(json.build()))
                .setCustomHandlerMapping(() -> {
                    var mapping = new RequestMappingHandlerMapping(); mapping.setPathPrefixes(paths.prefixes()); return mapping;
                }).build();
        given(principals.resolve("Bearer token")).willReturn(owner);
    }

    /** 请求只绑定资产ID，操作者来自可信令牌，响应区分数据库删除与延迟对象清理。 */
    @Test void deletesUsingTrustedPrincipalAndReturnsCleanupReceipt() throws Exception {
        given(deletion.deleteAsset(owner, new AssetDeleteRequest("a"))).willReturn(
                new AssetDeleteResponse("a", true, 2, true, LocalDateTime.of(2026, 12, 30, 10, 0)));
        mvc.perform(post("/api/v1/assets/delete").header("Authorization", "Bearer token").contentType(MediaType.APPLICATION_JSON)
                        .content("{\"assetId\":\"a\",\"userId\":\"other\",\"role\":\"SYSTEM_ADMIN\"}"))
                .andExpect(status().isOk()).andExpect(header().string("Cache-Control", "no-store"))
                .andExpect(jsonPath("$.data.assetId").value("a")).andExpect(jsonPath("$.data.deleted").value(true))
                .andExpect(jsonPath("$.data.deletedVersionCount").value(2))
                .andExpect(jsonPath("$.data.storageCleanupScheduled").value(true))
                .andExpect(jsonPath("$.data.storageCleanupAfter").value("2026-12-30 10:00:00"))
                .andExpect(jsonPath("$.data.filePath").doesNotExist());
        then(deletion).should().deleteAsset(owner, new AssetDeleteRequest("a"));
    }

    /** 无登录、无效令牌和群组密钥均不能进入人工删除业务。 */
    @Test void rejectsAnonymousInvalidAndGroupCredentials() throws Exception {
        given(principals.resolve(null)).willReturn(ArtifactPrincipal.anonymous());
        mvc.perform(post("/api/v1/assets/delete").contentType(MediaType.APPLICATION_JSON).content("{\"assetId\":\"a\"}"))
                .andExpect(status().isUnauthorized());
        given(principals.resolve("Bearer bad")).willThrow(new BizException(CommonErrorCode.UNAUTHORIZED));
        mvc.perform(post("/api/v1/assets/delete").header("Authorization", "Bearer bad").contentType(MediaType.APPLICATION_JSON).content("{\"assetId\":\"a\"}"))
                .andExpect(status().isUnauthorized());
        given(principals.resolve("Bearer group")).willReturn(new ArtifactPrincipal(null, "g", ConsumerType.APP, "owner"));
        mvc.perform(post("/api/v1/assets/delete").header("Authorization", "Bearer group").contentType(MediaType.APPLICATION_JSON).content("{\"assetId\":\"a\"}"))
                .andExpect(status().isForbidden());
        then(deletion).shouldHaveNoInteractions();
    }

    /** 缺少资产ID、空白、内含空白及超过50字符均在删除前返回400。 */
    @Test void validatesAssetId() throws Exception {
        for (String body : List.of("{}", "{\"assetId\":\"\"}", "{\"assetId\":\" \"}", "{\"assetId\":\"a b\"}",
                "{\"assetId\":\"" + "x".repeat(51) + "\"}")) {
            mvc.perform(post("/api/v1/assets/delete").header("Authorization", "Bearer token").contentType(MediaType.APPLICATION_JSON).content(body))
                    .andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value(10001));
        }
        then(deletion).shouldHaveNoInteractions();
    }

    /** 权限、目标不存在、状态冲突、依赖失败沿用现有业务错误码。 */
    @Test void preservesBusinessErrors() throws Exception {
        for (CommonErrorCode error : List.of(CommonErrorCode.FORBIDDEN, CommonErrorCode.NOT_FOUND,
                CommonErrorCode.CONFLICT, CommonErrorCode.SERVICE_UNAVAILABLE)) {
            willThrow(new BizException(error)).given(deletion).deleteAsset(any(), any());
            mvc.perform(post("/api/v1/assets/delete").header("Authorization", "Bearer token").contentType(MediaType.APPLICATION_JSON).content("{\"assetId\":\"a\"}"))
                    .andExpect(status().is(error.getHttpStatus().value())).andExpect(jsonPath("$.code").value(error.getCode()));
        }
    }
}
