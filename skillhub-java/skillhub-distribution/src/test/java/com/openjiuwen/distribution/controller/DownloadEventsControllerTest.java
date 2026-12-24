package com.openjiuwen.distribution.controller;

import com.openjiuwen.common.enums.ConsumerType;
import com.openjiuwen.common.enums.DownloadSource;
import com.openjiuwen.common.enums.RolePermissions;
import com.openjiuwen.common.error.BizException;
import com.openjiuwen.common.error.CommonErrorCode;
import com.openjiuwen.common.json.JacksonConfig;
import com.openjiuwen.common.result.PageResult;
import com.openjiuwen.common.security.ArtifactPrincipal;
import com.openjiuwen.common.security.ArtifactPrincipalResolver;
import com.openjiuwen.common.security.SystemPermissionEvaluator;
import com.openjiuwen.common.web.GlobalExceptionHandler;
import com.openjiuwen.common.web.WebMvcConfig;
import com.openjiuwen.distribution.download.DownloadEventItem;
import com.openjiuwen.distribution.service.DownloadEventsService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.converter.json.Jackson2ObjectMapperBuilder;
import org.springframework.http.converter.json.MappingJackson2HttpMessageConverter;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.servlet.config.annotation.PathMatchConfigurer;
import org.springframework.web.servlet.mvc.method.annotation.RequestMappingHandlerMapping;

import java.time.LocalDateTime;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.BDDMockito.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

/** 复用生产MVC、JSON及异常处理，验证下载分页接口的权限、参数和字段白名单。 */
class DownloadEventsControllerTest {
    private final ArtifactPrincipalResolver principals = mock(ArtifactPrincipalResolver.class);
    private final SystemPermissionEvaluator permissions = mock(SystemPermissionEvaluator.class);
    private final DownloadEventsService downloads = mock(DownloadEventsService.class);
    private final ArtifactPrincipal reviewer = new ArtifactPrincipal("reviewer", null, ConsumerType.USER, "reviewer");
    private MockMvc mvc;

    /** 测试替换账号后端，仍使用实际前缀、日期、数字及公共错误响应。 */
    @BeforeEach
    void setup() {
        var paths = new PathMatchConfigurer() {
            /** 使用生产前缀，防止多写或漏写/api/v1。 */
            public java.util.Map<String, java.util.function.Predicate<Class<?>>> prefixes() { return getPathPrefixes(); }
        };
        new WebMvcConfig().configurePathMatch(paths);
        var json = Jackson2ObjectMapperBuilder.json();
        new JacksonConfig().skillHubJackson2ObjectMapperBuilderCustomizer().customize(json);
        mvc = MockMvcBuilders.standaloneSetup(new DownloadEventsController(principals, permissions, downloads))
                .setControllerAdvice(new GlobalExceptionHandler())
                .setMessageConverters(new MappingJackson2HttpMessageConverter(json.build()))
                .setCustomHandlerMapping(() -> {
                    var mapping = new RequestMappingHandlerMapping(); mapping.setPathPrefixes(paths.prefixes()); return mapping;
                }).build();
        given(principals.resolve("Bearer stats-token")).willReturn(reviewer);
    }

    /** 参数按Long绑定，返回只含白名单字段，分页long沿用公共JSON输出为number。 */
    @Test
    void bindsPaginationAndSerializesSafeFieldsWithNumericTotal() throws Exception {
        var item = new DownloadEventItem("d1", "a1", "v1", DownloadSource.API, LocalDateTime.of(2026, 12, 23, 10, 0));
        given(downloads.queryPage(any())).willReturn(PageResult.of(List.of(item), 125, 2, 1));
        mvc.perform(get("/api/v1/downloads").header("Authorization", "Bearer stats-token")
                        .param("pageNum", "2").param("pageSize", "1").param("userId", "other").param("assetId", "other"))
                .andExpect(status().isOk()).andExpect(header().string("Cache-Control", "no-store"))
                .andExpect(jsonPath("$.code").value(200)).andExpect(jsonPath("$.data.total").isNumber())
                .andExpect(jsonPath("$.data.total").value(125)).andExpect(jsonPath("$.data.pageNum").value(2))
                .andExpect(jsonPath("$.data.pages").value(125)).andExpect(jsonPath("$.data.records[0].source").value("api"))
                .andExpect(jsonPath("$.data.records[0].createTime").value("2026-12-23 10:00:00"))
                .andExpect(jsonPath("$.data.records[0].ip").doesNotExist())
                .andExpect(jsonPath("$.data.records[0].consumerId").doesNotExist())
                .andExpect(jsonPath("$.data.records[0].consumerType").doesNotExist())
                .andExpect(jsonPath("$.data.totalDownloadCount").doesNotExist());
        then(permissions).should().require(reviewer, RolePermissions.STATS_VIEW);
        then(downloads).should().queryPage(argThat(query -> query.getPageNum() == 2 && query.getPageSize() == 1));
    }

    /** 可省略两个分页参数，表级服务统一处理公共默认值。 */
    @Test
    void acceptsOmittedPaginationAndEmptyTable() throws Exception {
        given(downloads.queryPage(any())).willReturn(PageResult.empty(1, 10));
        mvc.perform(get("/api/v1/downloads").header("Authorization", "Bearer stats-token"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.data.total").value(0))
                .andExpect(jsonPath("$.data.records").isEmpty());
        then(downloads).should().queryPage(argThat(query -> query.getPageNum() == null && query.getPageSize() == null));
    }

    /** 匿名不能伪造查询参数充当有统计权限的登录用户。 */
    @Test
    void rejectsAnonymousBeforeQuery() throws Exception {
        given(principals.resolve(null)).willReturn(ArtifactPrincipal.anonymous());
        willThrow(new BizException(CommonErrorCode.UNAUTHORIZED)).given(permissions)
                .require(ArtifactPrincipal.anonymous(), RolePermissions.STATS_VIEW);
        mvc.perform(get("/api/v1/downloads").param("userId", "admin").param("role", "SYSTEM_ADMIN"))
                .andExpect(status().isUnauthorized()).andExpect(jsonPath("$.code").value(10002));
        then(downloads).shouldHaveNoInteractions();
    }

    /** 无效凭据及缺少统计权限均在读取流水前拒绝。 */
    @Test
    void rejectsInvalidTokenAndInsufficientPermission() throws Exception {
        given(principals.resolve("Bearer expired")).willThrow(new BizException(CommonErrorCode.UNAUTHORIZED));
        mvc.perform(get("/api/v1/downloads").header("Authorization", "Bearer expired"))
                .andExpect(status().isUnauthorized());
        willThrow(new BizException(CommonErrorCode.FORBIDDEN)).given(permissions).require(reviewer, RolePermissions.STATS_VIEW);
        mvc.perform(get("/api/v1/downloads").header("Authorization", "Bearer stats-token"))
                .andExpect(status().isForbidden()).andExpect(jsonPath("$.code").value(10003));
        then(downloads).shouldHaveNoInteractions();
    }

    /** 非数值、超出Long范围的参数由统一绑定异常返回400。 */
    @Test
    void rejectsMalformedPagination() throws Exception {
        for (String value : List.of("abc", "1.5", "9223372036854775808")) {
            mvc.perform(get("/api/v1/downloads").header("Authorization", "Bearer stats-token").param("pageNum", value))
                    .andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value(10001));
        }
        then(downloads).shouldHaveNoInteractions();
    }

    /** 列表返回对象固定为接口VO，避免以后实体新增敏感字段意外透出。 */
    @Test
    void recordContractContainsOnlyApprovedFields() {
        assertThat(DownloadEventItem.class.getRecordComponents()).extracting(java.lang.reflect.RecordComponent::getName)
                .containsExactly("downloadEventId", "assetId", "versionId", "source", "createTime");
    }
}
