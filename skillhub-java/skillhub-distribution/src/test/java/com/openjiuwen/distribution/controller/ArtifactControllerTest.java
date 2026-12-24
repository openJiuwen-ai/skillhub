package com.openjiuwen.distribution.controller;

import com.openjiuwen.common.enums.DownloadSource;
import com.openjiuwen.common.enums.ConsumerType;
import com.openjiuwen.common.error.BizException;
import com.openjiuwen.common.error.CommonErrorCode;
import com.openjiuwen.common.security.ArtifactPrincipal;
import com.openjiuwen.common.security.ArtifactPrincipalResolver;
import com.openjiuwen.common.storage.StorageService;
import com.openjiuwen.distribution.download.ArtifactDownloadService;
import com.openjiuwen.common.data.entity.MarketAssetVersions;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import com.openjiuwen.common.web.GlobalExceptionHandler;
import com.openjiuwen.common.web.WebMvcConfig;
import com.openjiuwen.distribution.download.ArtifactMeta;
import org.springframework.format.support.DefaultFormattingConversionService;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.web.servlet.config.annotation.PathMatchConfigurer;
import org.springframework.web.servlet.mvc.method.annotation.RequestMappingHandlerMapping;

import java.io.ByteArrayInputStream;
import java.net.URI;
import java.util.List;

import static org.assertj.core.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.BDDMockito.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

/** 验证元数据与下载的用户登录、资源准入，以及授权后的重定向和单范围降级传输。 */
@ExtendWith(MockitoExtension.class)
class ArtifactControllerTest {
    @Mock private ArtifactPrincipalResolver principals;
    @Mock private ArtifactDownloadService downloads;
    @Mock private StorageService storage;
    @InjectMocks private ArtifactController controller;

    /** 使用真实全局前缀和枚举转换配置，防止单独测试 Controller 时漏掉重复前缀。 */
    private MockMvc mvc() {
        var webConfig = new WebMvcConfig();
        var paths = new PathMatchConfigurer() {
            /** 将受保护的配置读取入口暴露给测试，复用生产配置生成的路径前缀。 */
            public java.util.Map<String, java.util.function.Predicate<Class<?>>> prefixes() {
                return getPathPrefixes();
            }
        };
        webConfig.configurePathMatch(paths);
        var conversion = new DefaultFormattingConversionService();
        webConfig.addFormatters(conversion);
        return MockMvcBuilders.standaloneSetup(controller)
                .setControllerAdvice(new GlobalExceptionHandler())
                .setConversionService(conversion)
                .setCustomHandlerMapping(() -> {
                    var mapping = new RequestMappingHandlerMapping();
                    mapping.setPathPrefixes(paths.prefixes());
                    return mapping;
                }).build();
    }

    /** 配置登录用户及可下载版本，不启动Spring或依赖外部系统。 */
    private void prepare() {
        var principal = new ArtifactPrincipal("user", null, ConsumerType.USER, "user");
        given(principals.resolve("Bearer user-token")).willReturn(principal);
        given(downloads.prepare(eq(principal), eq("a"), isNull(), eq(DownloadSource.WEB), any()))
                .willReturn(MarketAssetVersions.builder().version("1.0.0").fileSize(10L).filePath("pkg/a/1.0.0/package.zip").build());
    }

    /** 模拟携带站内登录令牌的请求，不使用客户端用户ID或角色构造可信身份。 */
    private MockHttpServletRequest userRequest() {
        var request = new MockHttpServletRequest();
        request.addHeader("Authorization", "Bearer user-token");
        return request;
    }

    @Test
    @DisplayName("正常下载307且禁止缓存签名响应")
    void redirectsWithoutCaching() throws Exception {
        prepare();
        given(storage.presign(any(), any())).willReturn(URI.create("https://objects.example.com/signed"));
        var response = new MockHttpServletResponse();
        controller.download("a", null, DownloadSource.WEB, userRequest(), response);
        assertThat(response.getStatus()).isEqualTo(307);
        assertThat(response.getHeader("Cache-Control")).isEqualTo("no-store");
        then(storage).should(never()).open(any(), any());
    }

    @Test
    @DisplayName("签名失败后按Range返回206及正确长度")
    void streamsRangeOnSignatureFailure() throws Exception {
        prepare();
        given(storage.presign(any(), any())).willThrow(new BizException(CommonErrorCode.SERVICE_UNAVAILABLE));
        given(storage.open("pkg/a/1.0.0/package.zip", "bytes=2-4"))
                .willReturn(new ByteArrayInputStream(new byte[]{2, 3, 4}));
        var request = userRequest();
        request.addHeader("Range", "bytes=2-4");
        var response = new MockHttpServletResponse();
        controller.download("a", null, DownloadSource.WEB, request, response);
        assertThat(response.getStatus()).isEqualTo(206);
        assertThat(response.getHeader("Content-Range")).isEqualTo("bytes 2-4/10");
        assertThat(response.getContentAsByteArray()).containsExactly(2, 3, 4);
        assertThat(response.getContentLengthLong()).isEqualTo(3);
    }

    @Test
    @DisplayName("无法满足的范围返回416并且不打开对象")
    void rejectsInvalidRange() throws Exception {
        prepare();
        given(storage.presign(any(), any())).willThrow(new BizException(CommonErrorCode.SERVICE_UNAVAILABLE));
        var request = userRequest();
        request.addHeader("Range", "bytes=99-");
        var response = new MockHttpServletResponse();
        controller.download("a", null, DownloadSource.WEB, request, response);
        assertThat(response.getStatus()).isEqualTo(416);
        assertThat(response.getHeader("Content-Range")).isEqualTo("bytes */10");
        then(storage).should(never()).open(any(), any());
    }

    @Test
    @DisplayName("HTTP边界拒绝空版本参数并使用统一错误码")
    void validatesVersionParameter() throws Exception {
        mvc().perform(get("/api/v1/artifacts/a/meta").param("versionId", ""))
                .andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value(10001));
        then(downloads).shouldHaveNoInteractions();
    }

    @Test
    @DisplayName("登录用户可查询下载元数据，路径仅含一层api/v1且身份传递到资源检查")
    void metadataRouteUsesGlobalPrefixOnce() throws Exception {
        var principal = new ArtifactPrincipal("user", null, ConsumerType.USER, "user");
        given(principals.resolve("Bearer user-token")).willReturn(principal);
        given(downloads.meta(eq(principal), eq("10001"), eq("20001"), any()))
                .willReturn(new ArtifactMeta("10001", "20001", "1.0.0", 102400L, "a".repeat(64)));
        mvc().perform(get("/api/v1/artifacts/10001/meta").param("versionId", "20001")
                        .header("Authorization", "Bearer user-token"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.code").value(200))
                .andExpect(header().string("Cache-Control", "no-store"))
                .andExpect(jsonPath("$.data.versionId").value("20001"));
        then(principals).should().resolve("Bearer user-token");
        then(downloads).should().meta(principal, "10001", "20001", "127.0.0.1");
        then(storage).shouldHaveNoInteractions();
    }

    /** 登录检查先于资源查询，无令牌不能继续调用元数据业务或对象存储。 */
    @Test @DisplayName("元数据接口不带令牌返回401且不查询资源")
    void metadataRequiresLogin() throws Exception {
        given(principals.resolve(null)).willReturn(ArtifactPrincipal.anonymous());
        mvc().perform(get("/api/v1/artifacts/10001/meta"))
                .andExpect(status().isUnauthorized()).andExpect(jsonPath("$.code").value(10002))
                .andExpect(jsonPath("$.data").isEmpty());
        then(downloads).shouldHaveNoInteractions(); then(storage).shouldHaveNoInteractions();
    }

    /** 有效群组密钥只代表消费身份，不能替代本接口要求的用户登录。 */
    @Test @DisplayName("元数据接口使用群组消费密钥返回403")
    void metadataRejectsGroupCredentials() throws Exception {
        given(principals.resolve("Bearer group-key")).willReturn(new ArtifactPrincipal(null, "g", ConsumerType.APP, "owner"));
        mvc().perform(get("/api/v1/artifacts/10001/meta").header("Authorization", "Bearer group-key"))
                .andExpect(status().isForbidden()).andExpect(jsonPath("$.code").value(10003));
        then(downloads).shouldHaveNoInteractions(); then(storage).shouldHaveNoInteractions();
    }

    /** 无效、过期或停用身份均由现有解析器拒绝，不降级为匿名访问。 */
    @Test @DisplayName("元数据接口保留统一解析器的401结果")
    void metadataPropagatesInvalidIdentity() throws Exception {
        for (String credential : List.of("Bearer expired-token", "Bearer disabled-user-token", "Basic invalid")) {
            given(principals.resolve(credential)).willThrow(new BizException(CommonErrorCode.UNAUTHORIZED));
            mvc().perform(get("/api/v1/artifacts/10001/meta").header("Authorization", credential))
                    .andExpect(status().isUnauthorized()).andExpect(jsonPath("$.code").value(10002));
        }
        then(downloads).shouldHaveNoInteractions(); then(storage).shouldHaveNoInteractions();
    }

    /** 未指定版本时仍交给统一版本解析服务，登录检查不改变既有有效版本语义。 */
    @Test @DisplayName("登录用户可省略versionId查询有效版本元数据")
    void metadataAllowsEffectiveVersionSelection() throws Exception {
        var principal = new ArtifactPrincipal("user", null, ConsumerType.USER, "user");
        given(principals.resolve("Bearer user-token")).willReturn(principal);
        given(downloads.meta(eq(principal), eq("10001"), isNull(), any()))
                .willReturn(new ArtifactMeta("10001", "20001", "1.0.0", 102400L, "a".repeat(64)));
        mvc().perform(get("/api/v1/artifacts/10001/meta").header("Authorization", "Bearer user-token"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.data.versionId").value("20001"));
        then(storage).shouldHaveNoInteractions();
    }

    /** 登录身份只解决接口准入，不放宽私有资产、下架资产及指定版本检查。 */
    @Test @DisplayName("登录后仍保留资产和版本拒绝结果")
    void metadataRetainsResourceChecksForLoggedInUser() throws Exception {
        var principal = new ArtifactPrincipal("user", null, ConsumerType.USER, "user");
        given(principals.resolve("Bearer user-token")).willReturn(principal);
        for (var failure : List.of(CommonErrorCode.NOT_FOUND, CommonErrorCode.ASSET_OFFLINE)) {
            given(downloads.meta(eq(principal), eq("a"), eq("v"), any())).willThrow(new BizException(failure));
            mvc().perform(get("/api/v1/artifacts/a/meta").param("versionId", "v")
                            .header("Authorization", "Bearer user-token"))
                    .andExpect(status().is(failure.getHttpStatus().value())).andExpect(jsonPath("$.code").value(failure.getCode()));
        }
        then(storage).shouldHaveNoInteractions();
    }

    @Test
    @DisplayName("登录用户下载返回307且不重复添加api/v1前缀")
    void downloadRouteUsesGlobalPrefixOnce() throws Exception {
        prepare();
        given(storage.presign(any(), any())).willReturn(URI.create("https://objects.example.com/signed"));
        mvc().perform(get("/api/v1/artifacts/a").param("source", "web").header("Authorization", "Bearer user-token"))
                .andExpect(status().isTemporaryRedirect())
                .andExpect(header().string("Location", "https://objects.example.com/signed"))
                .andExpect(header().string("Cache-Control", "no-store"));
    }

    /** 用户登录不替代资源检查，无权限或下架时不签名、不读取对象。 */
    @Test @DisplayName("登录下载仍传播资产及版本拒绝结果")
    void retainsResourceChecksDuringBusinessIntegration() throws Exception {
        var principal = new ArtifactPrincipal("user", null, ConsumerType.USER, "user");
        given(principals.resolve("Bearer user-token")).willReturn(principal);
        for (var failure : List.of(CommonErrorCode.NOT_FOUND, CommonErrorCode.ASSET_OFFLINE)) {
            given(downloads.prepare(eq(principal), eq("a"), eq("v"), eq(DownloadSource.WEB), any()))
                    .willThrow(new BizException(failure));
            mvc().perform(get("/api/v1/artifacts/a").param("versionId", "v").header("Authorization", "Bearer user-token"))
                    .andExpect(status().is(failure.getHttpStatus().value())).andExpect(jsonPath("$.code").value(failure.getCode()));
        }
        then(storage).shouldHaveNoInteractions();
    }

    /** 两个入口都拒绝无效凭据，不降级为匿名访问。 */
    @Test @DisplayName("统一身份解析继续拒绝错误凭据")
    void invalidOptionalCredentialsAreNotIgnored() throws Exception {
        given(principals.resolve("Bearer invalid-token")).willThrow(new BizException(CommonErrorCode.UNAUTHORIZED));
        for (String path : List.of("/api/v1/artifacts/a/meta", "/api/v1/artifacts/a")) {
            mvc().perform(get(path).header("Authorization", "Bearer invalid-token"))
                    .andExpect(status().isUnauthorized()).andExpect(jsonPath("$.code").value(10002));
        }
        then(downloads).shouldHaveNoInteractions(); then(storage).shouldHaveNoInteractions();
    }

    /** 未登录直接拒绝，不能查询资源、写入流水或签发链接，即使请求带Range也一样。 */
    @Test @DisplayName("下载不带令牌返回401且无业务副作用")
    void downloadRequiresLogin() throws Exception {
        given(principals.resolve(null)).willReturn(ArtifactPrincipal.anonymous());
        mvc().perform(get("/api/v1/artifacts/a").header("Range", "bytes=0-2"))
                .andExpect(status().isUnauthorized()).andExpect(jsonPath("$.code").value(10002))
                .andExpect(header().doesNotExist("Location"));
        then(downloads).shouldHaveNoInteractions(); then(storage).shouldHaveNoInteractions();
    }

    /** 群组消费凭据不是站内用户登录，不允许进入本接口的下载业务。 */
    @Test @DisplayName("下载使用群组密钥返回403且不签发链接")
    void downloadRejectsGroupCredentials() throws Exception {
        given(principals.resolve("Bearer group-key")).willReturn(new ArtifactPrincipal(null, "g", ConsumerType.APP, "owner"));
        mvc().perform(get("/api/v1/artifacts/a").header("Authorization", "Bearer group-key"))
                .andExpect(status().isForbidden()).andExpect(jsonPath("$.code").value(10003))
                .andExpect(header().doesNotExist("Location"));
        then(downloads).shouldHaveNoInteractions(); then(storage).shouldHaveNoInteractions();
    }

    /** 统一解析器对过期、停用、无效格式凭据的拒绝在签名前生效。 */
    @Test @DisplayName("下载拒绝过期或停用用户的令牌")
    void downloadPropagatesInvalidIdentity() throws Exception {
        for (String credential : List.of("Bearer expired-token", "Bearer disabled-user-token", "Basic invalid")) {
            given(principals.resolve(credential)).willThrow(new BizException(CommonErrorCode.UNAUTHORIZED));
            mvc().perform(get("/api/v1/artifacts/a").header("Authorization", credential))
                    .andExpect(status().isUnauthorized()).andExpect(jsonPath("$.code").value(10002));
        }
        then(downloads).shouldHaveNoInteractions(); then(storage).shouldHaveNoInteractions();
    }

    /** 指定版本和来源连同可信用户身份传入下载编排，前端不能指定流水中的用户。 */
    @Test @DisplayName("下载保留指定版本与来源参数并传递登录用户")
    void downloadPropagatesVersionSourceAndUser() throws Exception {
        var principal = new ArtifactPrincipal("user", null, ConsumerType.USER, "user");
        given(principals.resolve("Bearer user-token")).willReturn(principal);
        given(downloads.prepare(eq(principal), eq("a"), eq("v"), eq(DownloadSource.CLI), any()))
                .willReturn(MarketAssetVersions.builder().version("1.0.0").fileSize(10L).filePath("pkg/a/1.0.0/package.zip").build());
        given(storage.presign(any(), any())).willReturn(URI.create("https://objects.example.com/signed"));
        mvc().perform(get("/api/v1/artifacts/a").param("versionId", "v").param("source", "cli")
                        .header("Authorization", "Bearer user-token"))
                .andExpect(status().isTemporaryRedirect());
        then(downloads).should().prepare(principal, "a", "v", DownloadSource.CLI, "127.0.0.1");
    }

    /** 签名服务异常时仍使用已授权版本降级，完整传输不需要Range头。 */
    @Test @DisplayName("登录下载签名失败后可降级为完整ZIP流")
    void streamsFullPackageOnSignatureFailure() throws Exception {
        prepare();
        given(storage.presign(any(), any())).willThrow(new BizException(CommonErrorCode.SERVICE_UNAVAILABLE));
        byte[] bytes = new byte[10];
        given(storage.open("pkg/a/1.0.0/package.zip", null)).willReturn(new ByteArrayInputStream(bytes));
        var response = new MockHttpServletResponse();
        controller.download("a", null, DownloadSource.WEB, userRequest(), response);
        assertThat(response.getStatus()).isEqualTo(200);
        assertThat(response.getContentType()).isEqualTo("application/zip");
        assertThat(response.getContentAsByteArray()).containsExactly(bytes);
        assertThat(response.getContentLengthLong()).isEqualTo(10);
    }
}
