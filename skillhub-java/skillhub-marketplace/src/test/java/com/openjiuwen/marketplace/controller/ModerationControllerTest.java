package com.openjiuwen.marketplace.controller;

import com.openjiuwen.common.enums.RolePermissions;
import com.openjiuwen.common.json.JacksonConfig;
import com.openjiuwen.common.security.AccessPrincipal;
import com.openjiuwen.common.security.AccessPrincipalHolder;
import com.openjiuwen.common.security.RequirePermission;
import com.openjiuwen.common.web.GlobalExceptionHandler;
import com.openjiuwen.common.web.WebMvcConfig;
import com.openjiuwen.marketplace.review.service.ReviewQueryService;
import com.openjiuwen.marketplace.review.service.ReviewWorkflowService;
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
import static org.mockito.BDDMockito.then;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/** 审核工作台权限注解与人工决策身份校验。 */
class ModerationControllerTest {
    private final ReviewQueryService queryService = mock(ReviewQueryService.class);
    private final ReviewWorkflowService workflowService = mock(ReviewWorkflowService.class);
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
        mvc = MockMvcBuilders.standaloneSetup(new ModerationController(queryService, workflowService))
                .setControllerAdvice(new GlobalExceptionHandler())
                .setMessageConverters(new MappingJackson2HttpMessageConverter(json.build()))
                .setCustomHandlerMapping(() -> {
                    var mapping = new RequestMappingHandlerMapping();
                    mapping.setPathPrefixes(paths.prefixes());
                    return mapping;
                }).build();
    }

    @Test
    @DisplayName("审核工作台全部接口声明 moderation.review 权限")
    void declaresModerationReviewPermission() {
        RequirePermission permission = ModerationController.class.getAnnotation(RequirePermission.class);
        assertThat(permission).isNotNull();
        assertThat(permission.value()).containsExactly(RolePermissions.MODERATION_REVIEW);
    }

    @Test
    @DisplayName("人工决策使用当前登录用户 ID 作为审核人")
    void decisionUsesAuthenticatedUserId() throws Exception {
        AccessPrincipal principal = AccessPrincipal.builder().userId("reviewer-1").name("审核员")
                .permissions(Set.of(RolePermissions.MODERATION_REVIEW.getCode())).build();

        mvc.perform(post("/api/v1/moderation/reviews/decide")
                        .requestAttr(AccessPrincipalHolder.REQUEST_ATTRIBUTE, principal)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"reviewRecordId\":\"r1\",\"decision\":\"rejected\",\"rejectReason\":\"内置代码扫描未通过\"}"))
                .andExpect(status().isOk());

        then(workflowService).should().reject("r1", "reviewer-1", "内置代码扫描未通过");
        then(workflowService).should(never()).approve(org.mockito.ArgumentMatchers.anyString(),
                org.mockito.ArgumentMatchers.anyString());
    }

    @Test
    @DisplayName("群组密钥和匿名身份不能执行人工决策")
    void groupKeyAndAnonymousCannotDecide() throws Exception {
        mvc.perform(post("/api/v1/moderation/reviews/decide")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"reviewRecordId\":\"r1\",\"decision\":\"approved\"}"))
                .andExpect(status().isUnauthorized());

        AccessPrincipal groupKey = AccessPrincipal.groupKey("group-1");
        mvc.perform(post("/api/v1/moderation/reviews/decide")
                        .requestAttr(AccessPrincipalHolder.REQUEST_ATTRIBUTE, groupKey)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"reviewRecordId\":\"r1\",\"decision\":\"approved\"}"))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value(10003));

        then(workflowService).shouldHaveNoInteractions();
    }
}
