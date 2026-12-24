package com.openjiuwen.marketplace.controller;

import com.openjiuwen.common.enums.RolePermissions;
import com.openjiuwen.common.enums.UserRole;
import com.openjiuwen.common.json.JacksonConfig;
import com.openjiuwen.common.security.AccessPrincipal;
import com.openjiuwen.common.security.AccessPrincipalHolder;
import com.openjiuwen.common.security.RequirePermission;
import com.openjiuwen.common.web.GlobalExceptionHandler;
import com.openjiuwen.common.web.WebMvcConfig;
import com.openjiuwen.marketplace.review.model.internal.OperatorInfo;
import com.openjiuwen.marketplace.review.service.ReviewFlowConfigService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType;
import org.springframework.http.converter.json.Jackson2ObjectMapperBuilder;
import org.springframework.http.converter.json.MappingJackson2HttpMessageConverter;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.servlet.config.annotation.PathMatchConfigurer;
import org.springframework.web.servlet.mvc.method.annotation.RequestMappingHandlerMapping;

import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.BDDMockito.given;
import static org.mockito.BDDMockito.then;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/** 审核流程配置接口权限注解与操作人传递。 */
class AdminReviewFlowControllerTest {
    private final ReviewFlowConfigService service = mock(ReviewFlowConfigService.class);
    private MockMvc mvc;

    @BeforeEach
    void setup() {
        var paths = new PathMatchConfigurer() {
            public java.util.Map<String, java.util.function.Predicate<Class<?>>> prefixes() {
                return getPathPrefixes();
            }
        };
        new WebMvcConfig().configurePathMatch(paths);
        var json = Jackson2ObjectMapperBuilder.json();
        new JacksonConfig().skillHubJackson2ObjectMapperBuilderCustomizer().customize(json);
        mvc = MockMvcBuilders.standaloneSetup(new AdminReviewFlowController(service))
                .setControllerAdvice(new GlobalExceptionHandler())
                .setMessageConverters(new MappingJackson2HttpMessageConverter(json.build()))
                .setCustomHandlerMapping(() -> {
                    var mapping = new RequestMappingHandlerMapping();
                    mapping.setPathPrefixes(paths.prefixes());
                    return mapping;
                }).build();
    }

    @Test
    @DisplayName("审核流程配置仅允许审核员和系统管理员权限")
    void declaresReviewFlowManagePermission() {
        RequirePermission permission = AdminReviewFlowController.class.getAnnotation(RequirePermission.class);
        assertThat(permission).isNotNull();
        assertThat(permission.value()).containsExactly(RolePermissions.REVIEW_FLOW_MANAGE);
        assertThat(RolePermissions.REVIEW_FLOW_MANAGE.isGranted(UserRole.REVIEWER)).isTrue();
        assertThat(RolePermissions.REVIEW_FLOW_MANAGE.isGranted(UserRole.SYSTEM_ADMIN)).isTrue();
        assertThat(RolePermissions.REVIEW_FLOW_MANAGE.isGranted(UserRole.USER)).isFalse();
    }

    @Test
    @DisplayName("保存审核流程传递当前登录操作用户")
    void saveFlowUsesAuthenticatedOperator() throws Exception {
        AccessPrincipal principal = AccessPrincipal.builder().userId("reviewer-1").name("审核员")
                .permissions(Set.of(RolePermissions.REVIEW_FLOW_MANAGE.getCode())).build();
        given(service.saveFlow(any(), any())).willReturn(true);

        mvc.perform(post("/api/v1/admin/review-flows/save")
                        .requestAttr(AccessPrincipalHolder.REQUEST_ATTRIBUTE, principal)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"flowName\":\"流程A\",\"nodes\":[{\"endpointId\":\"e1\",\"sortNo\":1,\"enabled\":true,\"blockOnFail\":true}]}"))
                .andExpect(status().isOk());

        then(service).should().saveFlow(any(), eq(new OperatorInfo("reviewer-1", "审核员")));
    }

    @Test
    @DisplayName("匿名和群组密钥不能修改审核流程配置")
    void anonymousAndGroupKeyCannotSaveFlow() throws Exception {
        String body = "{\"flowName\":\"流程A\",\"nodes\":[{\"endpointId\":\"e1\",\"sortNo\":1,\"enabled\":true,\"blockOnFail\":true}]}";
        mvc.perform(post("/api/v1/admin/review-flows/save")
                        .contentType(MediaType.APPLICATION_JSON).content(body))
                .andExpect(status().isUnauthorized());

        mvc.perform(post("/api/v1/admin/review-flows/save")
                        .requestAttr(AccessPrincipalHolder.REQUEST_ATTRIBUTE, AccessPrincipal.groupKey("group-1"))
                        .contentType(MediaType.APPLICATION_JSON).content(body))
                .andExpect(status().isForbidden()).andExpect(jsonPath("$.code").value(10003));

        then(service).should(never()).saveFlow(any(), any());
    }
}
