package com.openjiuwen.marketplace.controller;

import com.openjiuwen.common.data.service.MarketAssetVersionsService;
import com.openjiuwen.common.data.service.MarketAssetsService;
import com.openjiuwen.common.enums.ConsumerType;
import com.openjiuwen.common.security.ArtifactPrincipal;
import com.openjiuwen.common.security.ArtifactPrincipalResolver;
import com.openjiuwen.common.web.GlobalExceptionHandler;
import com.openjiuwen.common.web.WebMvcConfig;
import com.openjiuwen.marketplace.publication.AssetPublicationConflictChecker;
import com.openjiuwen.marketplace.validation.*;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.format.support.DefaultFormattingConversionService;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.servlet.config.annotation.PathMatchConfigurer;
import org.springframework.web.servlet.mvc.method.annotation.RequestMappingHandlerMapping;

import static org.mockito.BDDMockito.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

/** 使用真实 ZIP 管线及公共 MVC 配置，验证外部接口契约与鉴权，不依赖外部服务。 */
@ExtendWith(MockitoExtension.class)
class AssetPackageControllerTest {
    @Mock private ArtifactPrincipalResolver principals;
    @Mock private MarketAssetsService assets;
    @Mock private MarketAssetVersionsService versions;
    private MockMvc mvc;

    /** 真实公共版本前缀与枚举转换器，防止 /api/v1 重复或类型编码不一致。 */
    @BeforeEach
    void setup() {
        var pipeline = new ValidationPipeline(new PackageValidationProperties(), new AssetPackageRules((publisher, agents, skills) -> { }));
        var controller = new AssetPackageController(principals, pipeline, new AssetPublicationConflictChecker(assets, versions));
        var web = new WebMvcConfig();
        var paths = new PathMatchConfigurer() {
            /** 测试读取生产配置的前缀映射。 */
            public java.util.Map<String, java.util.function.Predicate<Class<?>>> prefixes() { return getPathPrefixes(); }
        };
        web.configurePathMatch(paths);
        var conversion = new DefaultFormattingConversionService();
        web.addFormatters(conversion);
        mvc = MockMvcBuilders.standaloneSetup(controller).setControllerAdvice(new GlobalExceptionHandler())
                .setConversionService(conversion).setCustomHandlerMapping(() -> {
                    var mapping = new RequestMappingHandlerMapping();
                    mapping.setPathPrefixes(paths.prefixes());
                    return mapping;
                }).build();
    }

    /** 登录用户与上传表单，测试凭据只通过解析器桩提供。 */
    private void login() {
        given(principals.resolve("Bearer test-token")).willReturn(new ArtifactPrincipal("u1", null, ConsumerType.USER, "u1"));
    }

    /** 原型有效 Skill，不需要 MinIO 或已有资产表数据。 */
    private MockMultipartFile file() throws Exception {
        return new MockMultipartFile("file", "package.zip", "application/zip", PackageTestData.sample("skill-sql-reviewer"));
    }

    @Test @DisplayName("外部接口只含一层版本前缀并返回统一JSON及字符串类型编码")
    void validatesViaHttp() throws Exception {
        login();
        mvc.perform(multipart("/api/v1/assets/validate").file(file()).header("Authorization", "Bearer test-token")
                        .param("expectedName", "skill-sql-reviewer").param("expectedType", "skill").param("expectedVersion", "1.0.0"))
                .andExpect(status().isOk()).andExpect(header().string("Cache-Control", "no-store"))
                .andExpect(jsonPath("$.code").value(200)).andExpect(jsonPath("$.data.assetType").value("skill"))
                .andExpect(jsonPath("$.data.name").value("skill-sql-reviewer"))
                .andExpect(jsonPath("$.data.artifactSha256").isString()).andExpect(jsonPath("$.data.files").isArray())
                .andExpect(jsonPath("$.data.publisherId").doesNotExist());
    }

    @Test @DisplayName("所有预期字段均可省略，Body只上传文件即可")
    void acceptsOnlyFile() throws Exception {
        login();
        mvc.perform(multipart("/api/v1/assets/validate").file(file()).header("Authorization", "Bearer test-token"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.code").value(200));
    }

    @Test @DisplayName("缺少文件、空文件、非法枚举或空预期版本返回400而非500")
    void rejectsInvalidForm() throws Exception {
        mvc.perform(multipart("/api/v1/assets/validate"))
                .andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value(10001));
        mvc.perform(multipart("/api/v1/assets/validate").file(file()).param("expectedType", "unknown"))
                .andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value(10001));
        mvc.perform(multipart("/api/v1/assets/validate").file(file()).param("expectedVersion", ""))
                .andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value(10001));
        mvc.perform(multipart("/api/v1/assets/validate").file(file()).param("assetId", "x".repeat(51)))
                .andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value(10001));
        login();
        mvc.perform(multipart("/api/v1/assets/validate").file(new MockMultipartFile("file", "package.zip", "application/zip", new byte[0]))
                        .header("Authorization", "Bearer test-token"))
                .andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value(10001));
    }

    @Test @DisplayName("包结构失败使用422和10014，data保持null")
    void preservesFailureProtocol() throws Exception {
        login();
        mvc.perform(multipart("/api/v1/assets/validate").file(file()).header("Authorization", "Bearer test-token")
                        .param("expectedVersion", "9.0.0"))
                .andExpect(status().isUnprocessableEntity()).andExpect(jsonPath("$.code").value(10014))
                .andExpect(jsonPath("$.data").isEmpty());
    }

    @Test @DisplayName("匿名及群组消费密钥不能调用发布侧预校验")
    void requiresUserIdentity() throws Exception {
        given(principals.resolve(null)).willReturn(ArtifactPrincipal.anonymous());
        mvc.perform(multipart("/api/v1/assets/validate").file(file()))
                .andExpect(status().isUnauthorized()).andExpect(jsonPath("$.code").value(10002));
        given(principals.resolve("Bearer group-key")).willReturn(new ArtifactPrincipal(null, "g1", ConsumerType.APP, "g1"));
        mvc.perform(multipart("/api/v1/assets/validate").file(file()).header("Authorization", "Bearer group-key"))
                .andExpect(status().isForbidden()).andExpect(jsonPath("$.code").value(10003));
    }

    @Test @DisplayName("预校验仅支持POST multipart")
    void enforcesMethodAndContentType() throws Exception {
        mvc.perform(get("/api/v1/assets/validate")).andExpect(status().isMethodNotAllowed());
        mvc.perform(post("/api/v1/assets/validate").contentType("application/json").content("{}"))
                .andExpect(status().isUnsupportedMediaType());
    }
}
