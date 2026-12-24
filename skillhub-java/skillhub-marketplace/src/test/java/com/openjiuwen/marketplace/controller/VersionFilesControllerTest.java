package com.openjiuwen.marketplace.controller;

import com.openjiuwen.marketplace.files.*;
import com.openjiuwen.marketplace.validation.PackageFileInfo;
import com.openjiuwen.common.enums.ConsumerType;
import com.openjiuwen.common.error.*;
import com.openjiuwen.common.json.JacksonConfig;
import com.openjiuwen.common.security.ArtifactPrincipal;
import com.openjiuwen.common.security.ArtifactPrincipalResolver;
import com.openjiuwen.common.web.*;
import org.junit.jupiter.api.*;
import org.springframework.format.support.DefaultFormattingConversionService;
import org.springframework.http.converter.json.*;
import org.springframework.test.web.servlet.*;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.servlet.config.annotation.PathMatchConfigurer;
import org.springframework.web.servlet.mvc.method.annotation.RequestMappingHandlerMapping;
import java.util.List;
import static org.mockito.BDDMockito.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

/** 使用生产MVC和JSON规范验证文件清单登录、可信主体传递、资源准入及安全投影。 */
class VersionFilesControllerTest {
    private final ArtifactPrincipalResolver principals = mock(ArtifactPrincipalResolver.class);
    private final VersionFileQueryService queries = mock(VersionFileQueryService.class);
    private final ArtifactPrincipal principal = new ArtifactPrincipal("viewer", null, ConsumerType.USER, "viewer");
    private MockMvc mvc;

    /** 复用公共MVC前缀、转换与全局异常，不在测试中另定义HTTP协议。 */
    @BeforeEach void setup() {
        var web = new WebMvcConfig();
        var paths = new PathMatchConfigurer() {
            /** 获取生产配置中的路径前缀。 */
            public java.util.Map<String,java.util.function.Predicate<Class<?>>> prefixes() { return getPathPrefixes(); }
        };
        web.configurePathMatch(paths);
        var conversion = new DefaultFormattingConversionService(); web.addFormatters(conversion);
        var json = Jackson2ObjectMapperBuilder.json(); new JacksonConfig().skillHubJackson2ObjectMapperBuilderCustomizer().customize(json);
        mvc = MockMvcBuilders.standaloneSetup(new VersionFilesController(principals, queries))
                .setControllerAdvice(new GlobalExceptionHandler()).setConversionService(conversion)
                .setMessageConverters(new MappingJackson2HttpMessageConverter(json.build()))
                .setCustomHandlerMapping(() -> { var mapping = new RequestMappingHandlerMapping(); mapping.setPathPrefixes(paths.prefixes()); return mapping; })
                .build();
    }

    /** 配置统一解析器返回的用户身份，不从HTTP参数取得用户ID或角色。 */
    private void login() { given(principals.resolve("Bearer user-token")).willReturn(principal); }

    @Test void loggedInUserReceivesOnlySafeMetadataWithNumericSizeAndBooleanIcon() throws Exception {
        login();
        given(queries.query(principal, "10001", "20001")).willReturn(new VersionFilesResponse("10001", "20001", List.of(
                new PackageFileInfo("icon.png", 128, "a".repeat(64), "image/png", true))));
        mvc.perform(get("/api/v1/assets/10001/versions/20001/files").header("Authorization", "Bearer user-token"))
                .andExpect(status().isOk())
                .andExpect(header().string("Cache-Control", "no-store"))
                .andExpect(jsonPath("$.code").value(200)).andExpect(jsonPath("$.data.assetId").value("10001"))
                .andExpect(jsonPath("$.data.files[0].fileSize").value(128))
                .andExpect(jsonPath("$.data.files[0].isIcon").value(true))
                .andExpect(jsonPath("$.data.files[0].fileSha256").value("a".repeat(64)))
                .andExpect(jsonPath("$.data.files[0].content").doesNotExist())
                .andExpect(jsonPath("$.data.files[0].fileId").doesNotExist())
                .andExpect(jsonPath("$.data.files[0].filePath").doesNotExist());
        then(queries).should().query(principal, "10001", "20001");
    }

    @Test void clientIdentityDoesNotOverrideAuthenticatedUser() throws Exception {
        login();
        given(queries.query(principal, "10001", "20001")).willReturn(new VersionFilesResponse("10001", "20001", List.of()));
        mvc.perform(get("/api/v1/assets/10001/versions/20001/files").header("Authorization", "Bearer user-token")
                .param("userId", "fake-admin").param("role", "SYSTEM_ADMIN"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.data.files").isEmpty());
        then(queries).should().query(principal, "10001", "20001");
    }

    @Test void nullOptionalFileMetadataRemainsNullInJson() throws Exception {
        login();
        given(queries.query(principal, "10001", "20001")).willReturn(new VersionFilesResponse("10001", "20001",
                List.of(new PackageFileInfo("README.md", 0, null, null, false))));
        mvc.perform(get("/api/v1/assets/10001/versions/20001/files").header("Authorization", "Bearer user-token"))
                .andExpect(status().isOk())
                .andExpect(content().string(org.hamcrest.Matchers.containsString("\"fileSha256\":null")))
                .andExpect(content().string(org.hamcrest.Matchers.containsString("\"contentType\":null")));
    }

    @Test void oversizedOrBlankIdsAre400BeforeQuery() throws Exception {
        mvc.perform(get("/api/v1/assets/" + "a".repeat(51) + "/versions/20001/files")).andExpect(status().isBadRequest());
        mvc.perform(get("/api/v1/assets/10001/versions/" + "v".repeat(51) + "/files")).andExpect(status().isBadRequest());
        mvc.perform(get("/api/v1/assets/10001/versions/{versionId}/files", " ")).andExpect(status().isBadRequest());
        then(queries).shouldHaveNoInteractions();
    }

    @Test void versionFailuresUseCommonProtocolWithoutFallback() throws Exception {
        login();
        given(queries.query(principal, "10001", "absent")).willThrow(new BizException(CommonErrorCode.NOT_FOUND));
        given(queries.query(principal, "10001", "offline")).willThrow(new BizException(CommonErrorCode.ASSET_OFFLINE));
        given(queries.query(principal, "10001", "broken")).willThrow(new BizException(CommonErrorCode.BUSINESS_ERROR));
        mvc.perform(get("/api/v1/assets/10001/versions/absent/files").header("Authorization", "Bearer user-token"))
                .andExpect(status().isNotFound()).andExpect(jsonPath("$.code").value(10004));
        mvc.perform(get("/api/v1/assets/10001/versions/offline/files").header("Authorization", "Bearer user-token"))
                .andExpect(status().isGone()).andExpect(jsonPath("$.code").value(10012));
        mvc.perform(get("/api/v1/assets/10001/versions/broken/files").header("Authorization", "Bearer user-token"))
                .andExpect(status().isUnprocessableEntity()).andExpect(jsonPath("$.code").value(10006));
    }

    /** 未登录不进入文件元数据查询，HTTP用户及角色参数不能代替凭据。 */
    @Test void missingLoginDoesNotReadFiles() throws Exception {
        given(principals.resolve(null)).willReturn(ArtifactPrincipal.anonymous());
        mvc.perform(get("/api/v1/assets/10001/versions/20001/files").param("userId", "owner").param("role", "SYSTEM_ADMIN"))
                .andExpect(status().isUnauthorized()).andExpect(jsonPath("$.code").value(10002));
        then(queries).shouldHaveNoInteractions();
    }

    /** 群组消费身份不能通过密钥创建者冒充站内登录用户。 */
    @Test void groupCredentialsCannotReplaceUserLogin() throws Exception {
        given(principals.resolve("Bearer group-key")).willReturn(new ArtifactPrincipal(null, "g", ConsumerType.APP, "owner"));
        mvc.perform(get("/api/v1/assets/10001/versions/20001/files").header("Authorization", "Bearer group-key"))
                .andExpect(status().isForbidden()).andExpect(jsonPath("$.code").value(10003));
        then(queries).shouldHaveNoInteractions();
    }

    /** 直接沿用统一解析器对无效、过期及停用身份的拒绝，不再忽略Authorization。 */
    @Test void invalidCredentialsNeverBecomeAnonymous() throws Exception {
        for (String credential : List.of("Bearer invalid-token", "Bearer expired-token", "Bearer disabled-user-token", "Bearer ", "Basic invalid")) {
            given(principals.resolve(credential)).willThrow(new BizException(CommonErrorCode.UNAUTHORIZED));
            mvc.perform(get("/api/v1/assets/10001/versions/20001/files").header("Authorization", credential))
                    .andExpect(status().isUnauthorized()).andExpect(jsonPath("$.code").value(10002));
        }
        then(queries).shouldHaveNoInteractions();
    }
}
