package com.openjiuwen.distribution.controller;

import com.openjiuwen.distribution.search.index.*;
import com.openjiuwen.common.enums.*;
import com.openjiuwen.common.error.*;
import com.openjiuwen.common.security.*;
import com.openjiuwen.common.web.*;
import org.junit.jupiter.api.*;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.*;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.servlet.mvc.method.annotation.RequestMappingHandlerMapping;
import org.springframework.web.servlet.config.annotation.PathMatchConfigurer;
import java.util.List;
import static org.mockito.BDDMockito.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

/** 真正经过MVC参数绑定、全局前缀和异常响应，授权边界替身不需要前端登录功能。 */
class SearchIndexControllerTest {
    private final ArtifactPrincipalResolver principals = mock(ArtifactPrincipalResolver.class);
    private final SystemPermissionEvaluator permissions = mock(SystemPermissionEvaluator.class);
    private final AssetIndexBuildService builds = mock(AssetIndexBuildService.class);
    private MockMvc mvc;
    private final ArtifactPrincipal admin = new ArtifactPrincipal("admin", null, ConsumerType.USER, "admin");
    /** 复用公共MVC前缀配置，防止文档中的实际接口路径与运行时不一致。 */
    @BeforeEach void setup() {
        var config = new WebMvcConfig();
        var paths = new PathMatchConfigurer() {
            public java.util.Map<String, java.util.function.Predicate<Class<?>>> prefixes() { return getPathPrefixes(); }
        };
        config.configurePathMatch(paths);
        mvc = MockMvcBuilders.standaloneSetup(new SearchIndexController(principals, permissions, builds))
                .setControllerAdvice(new GlobalExceptionHandler()).setCustomHandlerMapping(() -> {
                    var mapping = new RequestMappingHandlerMapping(); mapping.setPathPrefixes(paths.prefixes()); return mapping;
                }).build();
        given(principals.resolve("Bearer test-admin")).willReturn(admin);
    }
    @Test @DisplayName("管理员POST全量/增量，路径仅有一层api/v1，响应为公共Result")
    void acceptsFullAndIncremental() throws Exception {
        for (String mode : List.of("full", "incremental")) {
            given(builds.rebuild(any())).willReturn(new IndexBuildResult("a".repeat(32), mode, 1, 1, 0, 0, "test-model", 768));
            String body = "full".equals(mode) ? "{\"mode\":\"full\"}" : "{\"mode\":\"incremental\",\"assetIds\":[\"10001\"]}";
            mvc.perform(post("/api/v1/admin/search/rebuild").header("Authorization", "Bearer test-admin")
                            .contentType(MediaType.APPLICATION_JSON).content(body))
                    .andExpect(status().isOk()).andExpect(jsonPath("$.code").value(200))
                    .andExpect(jsonPath("$.data.dimensions").value(768)).andExpect(header().string("Cache-Control", "no-store"));
        }
        then(permissions).should(times(2)).require(admin, RolePermissions.SYSTEM_CONFIG);
    }
    @Test @DisplayName("缺少mode、错误mode、空增量ID、全量夹带局部ID和非法ID返回400")
    void rejectsInvalidParameters() throws Exception {
        for (String body : List.of("{}", "{\"mode\":\"other\"}", "{\"mode\":\"incremental\",\"assetIds\":[]}",
                "{\"mode\":\"full\",\"assetIds\":[\"a\"]}", "{\"mode\":\"incremental\",\"assetIds\":[\"../a\"]}")) {
            mvc.perform(post("/api/v1/admin/search/rebuild").contentType(MediaType.APPLICATION_JSON).content(body))
                    .andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value(10001));
        }
        then(builds).shouldHaveNoInteractions();
    }
    @Test @DisplayName("匿名401、普通用户403和重建冲突409均沿用公共错误码")
    void mapsAuthenticationAndConflict() throws Exception {
        given(principals.resolve(null)).willReturn(ArtifactPrincipal.anonymous());
        willThrow(new BizException(CommonErrorCode.UNAUTHORIZED)).given(permissions).require(ArtifactPrincipal.anonymous(), RolePermissions.SYSTEM_CONFIG);
        mvc.perform(post("/api/v1/admin/search/rebuild").contentType(MediaType.APPLICATION_JSON).content("{\"mode\":\"full\"}"))
                .andExpect(status().isUnauthorized()).andExpect(jsonPath("$.code").value(10002));
        willThrow(new BizException(CommonErrorCode.FORBIDDEN)).given(permissions).require(admin, RolePermissions.SYSTEM_CONFIG);
        mvc.perform(post("/api/v1/admin/search/rebuild").header("Authorization", "Bearer test-admin").contentType(MediaType.APPLICATION_JSON).content("{\"mode\":\"full\"}"))
                .andExpect(status().isForbidden());
        willDoNothing().given(permissions).require(admin, RolePermissions.SYSTEM_CONFIG);
        given(builds.rebuild(any())).willThrow(new BizException(CommonErrorCode.CONFLICT));
        mvc.perform(post("/api/v1/admin/search/rebuild").header("Authorization", "Bearer test-admin").contentType(MediaType.APPLICATION_JSON).content("{\"mode\":\"full\"}"))
                .andExpect(status().isConflict()).andExpect(jsonPath("$.code").value(10005));
    }
}
