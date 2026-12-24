package com.openjiuwen.marketplace.controller;

import com.openjiuwen.marketplace.publication.*;
import com.openjiuwen.common.enums.*;
import com.openjiuwen.common.error.*;
import com.openjiuwen.common.json.JacksonConfig;
import com.openjiuwen.common.security.ArtifactPrincipal;
import com.openjiuwen.common.security.ArtifactPrincipalResolver;
import com.openjiuwen.common.web.*;
import org.junit.jupiter.api.*;
import org.springframework.format.support.DefaultFormattingConversionService;
import org.springframework.http.converter.json.*;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.test.web.servlet.*;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.servlet.config.annotation.PathMatchConfigurer;
import org.springframework.web.servlet.mvc.method.annotation.RequestMappingHandlerMapping;
import java.util.List;
import static org.assertj.core.api.Assertions.*;
import static org.mockito.BDDMockito.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

/** 生产MVC契约：发布和草稿均传递可信登录主体，表单不能修改归属或服务端状态。 */
class AssetPublicationControllerTest {
    private final ArtifactPrincipalResolver principals = mock(ArtifactPrincipalResolver.class);
    private final AssetPublicationService publications = mock(AssetPublicationService.class);
    private final ArtifactPrincipal principal = new ArtifactPrincipal("publisher", null, ConsumerType.USER, "publisher");
    private MockMvc mvc;

    /** 复用生产前缀、枚举、异常及JSON序列化。 */
    @BeforeEach void setup() {
        var web = new WebMvcConfig();
        var paths = new PathMatchConfigurer() {
            public java.util.Map<String,java.util.function.Predicate<Class<?>>> prefixes() { return getPathPrefixes(); }
        };
        web.configurePathMatch(paths);
        var conversion = new DefaultFormattingConversionService(); web.addFormatters(conversion);
        var json = Jackson2ObjectMapperBuilder.json(); new JacksonConfig().skillHubJackson2ObjectMapperBuilderCustomizer().customize(json);
        mvc = MockMvcBuilders.standaloneSetup(new AssetPublicationController(principals, publications)).setControllerAdvice(new GlobalExceptionHandler())
                .setConversionService(conversion).setMessageConverters(new MappingJackson2HttpMessageConverter(json.build()))
                .setCustomHandlerMapping(() -> { var mapping = new RequestMappingHandlerMapping(); mapping.setPathPrefixes(paths.prefixes()); return mapping; }).build();
    }

    /** 模拟服务受理结果，不生成账号或改变生产身份源。 */
    private PublicationResponse response() {
        return new PublicationResponse("a1", "v1", "r1", AssetType.SKILL, "skill-demo", "1.0.0", ModerationStatus.PENDING,
                PublishResult.PENDING, ReviewStatus.SCANNING, 3, 2048, "a".repeat(64));
    }

    /** 仅模拟统一解析器的可信用户结果，不从表单或测试配置构造生产身份。 */
    private void login() { given(principals.resolve("Bearer user-token")).willReturn(principal); }

    @Test void loginPrincipalControlsPublisherAndPendingReviewResponse() throws Exception {
        login();
        given(publications.publish(eq(principal), any(), eq("demo.zip"), any())).willReturn(response());
        mvc.perform(multipart("/api/v1/assets/create").file(new MockMultipartFile("file", "demo.zip", "application/zip", new byte[]{1}))
                .header("Authorization", "Bearer user-token").param("publisherId", "forged-admin")
                .param("userId", "other").param("role", "SYSTEM_ADMIN"))
                .andExpect(status().isOk()).andExpect(header().string("Cache-Control", "no-store"))
                .andExpect(jsonPath("$.data.reviewStatus").value("scanning"))
                .andExpect(jsonPath("$.data.publishResult").value("pending"))
                .andExpect(jsonPath("$.data.size").value(2048)).andExpect(jsonPath("$.data.filePath").doesNotExist());
        then(publications).should().publish(eq(principal), any(), eq("demo.zip"), any());
    }

    @Test void blankOptionalIdsBecomeAbsentAndEnumsUsePublicCodes() throws Exception {
        login();
        given(publications.publish(eq(principal), any(), eq("demo.zip"), any())).willAnswer(call -> {
            PublicationOptions options = call.getArgument(3);
            assertThat(options.getAssetId()).isNull(); assertThat(options.getCategoryId()).isNull(); assertThat(options.getFlowId()).isNull();
            assertThat(options.getVisibility()).isEqualTo(Visibility.PRIVATE); assertThat(options.getChangelog()).isEqualTo("新版本");
            return response();
        });
        mvc.perform(multipart("/api/v1/assets/create").file(new MockMultipartFile("file", "demo.zip", "application/zip", new byte[]{1}))
                .header("Authorization", "Bearer user-token")
                .param("assetId", "").param("categoryId", "  ").param("flowId", "").param("visibility", "private").param("changelog", " 新版本 "))
                .andExpect(status().isOk());
    }

    @Test void emptyVisibilityUsesDefaultInsteadOfBindingFailure() throws Exception {
        login();
        given(publications.publish(eq(principal), any(), any(), any())).willAnswer(call -> {
            PublicationOptions options = call.getArgument(3); assertThat(options.getVisibility()).isNull(); return response();
        });
        mvc.perform(multipart("/api/v1/assets/create").file(new MockMultipartFile("file", "demo.zip", "application/zip", new byte[]{1}))
                .header("Authorization", "Bearer user-token").param("visibility", "")).andExpect(status().isOk());
    }

    @Test void missingFileEmptyFileAndInvalidOptionsAre400() throws Exception {
        login();
        mvc.perform(multipart("/api/v1/assets/create").header("Authorization", "Bearer user-token")).andExpect(status().isBadRequest());
        mvc.perform(multipart("/api/v1/assets/create").file(new MockMultipartFile("file", new byte[0]))
                .header("Authorization", "Bearer user-token")).andExpect(status().isBadRequest());
        mvc.perform(multipart("/api/v1/assets/create").file(new MockMultipartFile("file", new byte[]{1})).param("assetId", "a".repeat(51))).andExpect(status().isBadRequest());
        mvc.perform(multipart("/api/v1/assets/create").file(new MockMultipartFile("file", new byte[]{1})).param("visibility", "invalid")).andExpect(status().isBadRequest());
        then(publications).shouldHaveNoInteractions();
    }

    /** 草稿送审不再要求file，但显式传入assetId/versionId，沿用可信登录主体及原响应契约。 */
    @Test void submitsStoredDraftWithoutFileAndRejectsAmbiguousUpload() throws Exception {
        login();
        given(publications.submitDraft(eq(principal), any())).willAnswer(call -> {
            PublicationOptions options = call.getArgument(1);
            assertThat(options.getAssetId()).isEqualTo("a1"); assertThat(options.getVersionId()).isEqualTo("v1");
            return response();
        });
        mvc.perform(multipart("/api/v1/assets/create").header("Authorization", "Bearer user-token")
                .param("assetId", "a1").param("versionId", "v1"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.data.moderationStatus").value("PENDING"));
        mvc.perform(multipart("/api/v1/assets/create").file(new MockMultipartFile("file", "demo.zip", "application/zip", new byte[]{1}))
                .header("Authorization", "Bearer user-token").param("assetId", "a1").param("versionId", "v1"))
                .andExpect(status().isBadRequest());
        then(publications).should(times(1)).submitDraft(eq(principal), any());
        then(publications).should(never()).publish(any(), any(), any(), any());
    }

    /** 无文件的草稿送审仍须登录，不能以版本标识绕过统一身份解析。 */
    @Test void storedDraftSubmissionRequiresLogin() throws Exception {
        given(principals.resolve(null)).willReturn(ArtifactPrincipal.anonymous());
        mvc.perform(multipart("/api/v1/assets/create").param("assetId", "a1").param("versionId", "v1"))
                .andExpect(status().isUnauthorized());
        then(publications).shouldHaveNoInteractions();
    }

    /** 登录失败必须在业务编排前结束，不能创建暂存对象或无归属资产。 */
    @Test void missingLoginStopsBeforePublication() throws Exception {
        given(principals.resolve(null)).willReturn(ArtifactPrincipal.anonymous());
        mvc.perform(multipart("/api/v1/assets/create").file(new MockMultipartFile("file", "demo.zip", "application/zip", new byte[]{1})))
                .andExpect(status().isUnauthorized()).andExpect(jsonPath("$.code").value(10002));
        then(publications).shouldHaveNoInteractions();
    }

    /** 群组消费身份不能借用创建者ID发布资产。 */
    @Test void groupCredentialsCannotPublish() throws Exception {
        given(principals.resolve("Bearer group-key")).willReturn(new ArtifactPrincipal(null, "g", ConsumerType.APP, "owner"));
        mvc.perform(multipart("/api/v1/assets/create").file(new MockMultipartFile("file", "demo.zip", "application/zip", new byte[]{1}))
                .header("Authorization", "Bearer group-key"))
                .andExpect(status().isForbidden()).andExpect(jsonPath("$.code").value(10003));
        then(publications).shouldHaveNoInteractions();
    }

    /** 使用现有解析器拒绝无效、过期及停用账号凭据，不降级匿名发布。 */
    @Test void invalidIdentityStopsBeforePublication() throws Exception {
        for (String credential : List.of("Bearer invalid-token", "Bearer expired-token", "Bearer disabled-user-token", "Basic invalid")) {
            given(principals.resolve(credential)).willThrow(new BizException(CommonErrorCode.UNAUTHORIZED));
            mvc.perform(multipart("/api/v1/assets/create").file(new MockMultipartFile("file", "demo.zip", "application/zip", new byte[]{1}))
                    .header("Authorization", credential))
                    .andExpect(status().isUnauthorized()).andExpect(jsonPath("$.code").value(10002));
        }
        then(publications).shouldHaveNoInteractions();
    }

    /** 发布权限不足、资产归属不符、版本冲突及依赖故障继续使用公共错误协议。 */
    @Test void businessFailuresKeepExistingErrorCodes() throws Exception {
        login();
        for (var error : List.of(CommonErrorCode.FORBIDDEN, CommonErrorCode.NOT_FOUND,
                CommonErrorCode.VERSION_EXISTS, CommonErrorCode.SERVICE_UNAVAILABLE)) {
            willThrow(new BizException(error)).given(publications).publish(eq(principal), any(), any(), any());
            mvc.perform(multipart("/api/v1/assets/create").file(new MockMultipartFile("file", "demo.zip", "application/zip", new byte[]{1}))
                    .header("Authorization", "Bearer user-token"))
                    .andExpect(status().is(error.getHttpStatus().value())).andExpect(jsonPath("$.code").value(error.getCode()));
        }
    }

    /** 草稿采用登录身份，状态不从外部绑定，响应不包含送审或存储信息。 */
    @Test void draftUsesLoginPrincipalAndHasItsOwnResponse() throws Exception {
        login();
        given(publications.saveDraft(eq(principal), any(), eq("demo.zip"), any())).willReturn(new DraftResponse("a1", "v1", AssetType.SKILL,
                "skill-demo", "1.0.0", ModerationStatus.DRAFT, PublishResult.PENDING, 3, 2048, "a".repeat(64)));
        mvc.perform(multipart("/api/v1/assets/draft/save").file(new MockMultipartFile("file", "demo.zip", "application/zip", new byte[]{1})).param("tags", "SQL")
                .header("Authorization", "Bearer user-token").param("moderationStatus", "APPROVED").param("publisherId", "forged")
                .param("userId", "other").param("role", "SYSTEM_ADMIN"))
                .andExpect(status().isOk()).andExpect(header().string("Cache-Control", "no-store"))
                .andExpect(jsonPath("$.data.moderationStatus").value("DRAFT")).andExpect(jsonPath("$.data.publishResult").value("pending"))
                .andExpect(jsonPath("$.data.size").value(2048)).andExpect(jsonPath("$.data.sha256").value("a".repeat(64)))
                .andExpect(jsonPath("$.data.reviewRecordId").doesNotExist()).andExpect(jsonPath("$.data.filePath").doesNotExist());
        then(publications).should().saveDraft(eq(principal), any(), eq("demo.zip"), any());
    }

    /** 草稿与发布沿用同一表单空值和枚举规则，客户端不需要为可选字段填占位ID。 */
    @Test void draftTrimsOptionalValuesAndBindsExistingAsset() throws Exception {
        login();
        given(publications.saveDraft(eq(principal), any(), any(), any())).willAnswer(call -> {
            DraftSaveOptions options = call.getArgument(3);
            assertThat(options.getAssetId()).isNull(); assertThat(options.getCategoryId()).isNull();
            assertThat(options.getVisibility()).isEqualTo(Visibility.PRIVATE); assertThat(options.getChangelog()).isEqualTo("草稿说明");
            return null;
        });
        mvc.perform(multipart("/api/v1/assets/draft/save").file(new MockMultipartFile("file", "demo.zip", "application/zip", new byte[]{1})).param("tags", "SQL")
                .header("Authorization", "Bearer user-token")
                .param("assetId", " ").param("categoryId", "").param("visibility", "private").param("changelog", " 草稿说明 "))
                .andExpect(status().isOk());
    }

    /** 在进入业务层前拒绝缺文件、空文件、非法枚举和超长选项。 */
    @Test void draftRejectsInvalidMultipartOptions() throws Exception {
        login();
        mvc.perform(multipart("/api/v1/assets/draft/save").param("tags", "SQL")).andExpect(status().isBadRequest());
        mvc.perform(multipart("/api/v1/assets/draft/save").file(new MockMultipartFile("file", new byte[0])).param("tags", "SQL")
                .header("Authorization", "Bearer user-token")).andExpect(status().isBadRequest());
        for (String[] parameter : new String[][]{{"assetId", "a".repeat(51)}, {"categoryId", "a".repeat(51)},
                {"visibility", "invalid"}, {"changelog", "a".repeat(10001)}}) {
            mvc.perform(multipart("/api/v1/assets/draft/save").file(new MockMultipartFile("file", "demo.zip", "application/zip", new byte[]{1})).param("tags", "SQL")
                    .param(parameter[0], parameter[1])).andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value(10001));
        }
        then(publications).shouldHaveNoInteractions();
    }

    /** 公共异常格式继续区分权限、资产归属、版本冲突和依赖故障。 */
    @Test void draftMapsBusinessFailuresToExistingErrorCodes() throws Exception {
        login();
        for (var error : List.of(CommonErrorCode.FORBIDDEN, CommonErrorCode.NOT_FOUND,
                CommonErrorCode.VERSION_EXISTS, CommonErrorCode.SERVICE_UNAVAILABLE)) {
            willThrow(new BizException(error)).given(publications).saveDraft(eq(principal), any(), any(), any());
            mvc.perform(multipart("/api/v1/assets/draft/save").file(new MockMultipartFile("file", "demo.zip", "application/zip", new byte[]{1})).param("tags", "SQL")
                    .header("Authorization", "Bearer user-token"))
                    .andExpect(status().is(error.getHttpStatus().value())).andExpect(jsonPath("$.code").value(error.getCode()));
        }
    }

    /** multipart同名参数绑定数组，并保持表单标签与原有选项共同传入真实身份边界。 */
    @Test void draftBindsRepeatedTagsWithoutAddingThemToPublicationOptions() throws Exception {
        login();
        given(publications.saveDraft(eq(principal), any(), any(), any())).willAnswer(call -> {
            DraftSaveOptions options = call.getArgument(3);
            assertThat(options.normalizedTags()).containsExactly("SQL", "开发编程");
            return null;
        });
        mvc.perform(multipart("/api/v1/assets/draft/save")
                .file(new MockMultipartFile("file", "demo.zip", "application/zip", new byte[]{1}))
                .param("tags", " SQL ", "SQL", "开发编程").header("Authorization", "Bearer user-token"))
                .andExpect(status().isOk());
    }

    /** 缺少、空白、超长、控制字符及过多标签由真实Bean Validation拒绝，不调用保存服务。 */
    @Test void draftRejectsMissingOrInvalidTagsBeforeBusinessWrites() throws Exception {
        login();
        var file = new MockMultipartFile("file", "demo.zip", "application/zip", new byte[]{1});
        mvc.perform(multipart("/api/v1/assets/draft/save").file(file).header("Authorization", "Bearer user-token"))
                .andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value(10001));
        for (String[] tags : List.of(new String[]{""}, new String[]{" "}, new String[]{"a".repeat(65)},
                new String[]{"bad,tag", "SQL"}, new String[]{"bad，tag", "SQL"}, new String[]{"SQL\nJava"},
                java.util.stream.IntStream.range(0, 21).mapToObj(i -> "tag" + i).toArray(String[]::new))) {
            mvc.perform(multipart("/api/v1/assets/draft/save").file(file).header("Authorization", "Bearer user-token")
                    .param("tags", tags)).andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value(10001));
        }
        then(publications).shouldHaveNoInteractions();
    }

    /** 未登录在业务编排前拒绝，不能创建暂存对象或无归属草稿。 */
    @Test void draftMissingLoginStopsBeforeSaving() throws Exception {
        given(principals.resolve(null)).willReturn(ArtifactPrincipal.anonymous());
        mvc.perform(multipart("/api/v1/assets/draft/save").file(new MockMultipartFile("file", "demo.zip", "application/zip", new byte[]{1})).param("tags", "SQL"))
                .andExpect(status().isUnauthorized()).andExpect(jsonPath("$.code").value(10002));
        then(publications).shouldHaveNoInteractions();
    }

    /** 群组密钥只有消费身份，不能以创建者名义保存草稿。 */
    @Test void groupCredentialsCannotSaveDrafts() throws Exception {
        given(principals.resolve("Bearer group-key")).willReturn(new ArtifactPrincipal(null, "g", ConsumerType.APP, "owner"));
        mvc.perform(multipart("/api/v1/assets/draft/save").file(new MockMultipartFile("file", "demo.zip", "application/zip", new byte[]{1})).param("tags", "SQL")
                .header("Authorization", "Bearer group-key"))
                .andExpect(status().isForbidden()).andExpect(jsonPath("$.code").value(10003));
        then(publications).shouldHaveNoInteractions();
    }

    /** 沿用统一解析器拒绝无效、过期和停用账号凭据，不再按匿名保存。 */
    @Test void draftInvalidIdentityStopsBeforeSaving() throws Exception {
        for (String credential : List.of("Bearer invalid-token", "Bearer expired-token", "Bearer disabled-user-token", "Bearer ", "Basic invalid")) {
            given(principals.resolve(credential)).willThrow(new BizException(CommonErrorCode.UNAUTHORIZED));
            mvc.perform(multipart("/api/v1/assets/draft/save").file(new MockMultipartFile("file", "demo.zip", "application/zip", new byte[]{1})).param("tags", "SQL")
                    .header("Authorization", credential))
                    .andExpect(status().isUnauthorized()).andExpect(jsonPath("$.code").value(10002));
        }
        then(publications).shouldHaveNoInteractions();
    }
}
