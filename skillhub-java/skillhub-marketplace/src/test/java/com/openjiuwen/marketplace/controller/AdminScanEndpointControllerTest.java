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
import com.openjiuwen.marketplace.review.service.ScanEndpointConfigService;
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

/** 扫描服务配置接口权限注解与操作人传递。 */
class AdminScanEndpointControllerTest {
    private final ScanEndpointConfigService service = mock(ScanEndpointConfigService.class);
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
        mvc = MockMvcBuilders.standaloneSetup(new AdminScanEndpointController(service))
                .setControllerAdvice(new GlobalExceptionHandler())
                .setMessageConverters(new MappingJackson2HttpMessageConverter(json.build()))
                .setCustomHandlerMapping(() -> {
                    var mapping = new RequestMappingHandlerMapping();
                    mapping.setPathPrefixes(paths.prefixes());
                    return mapping;
                }).build();
    }

    @Test
    @DisplayName("扫描服务配置仅允许系统管理员权限")
    void declaresSystemConfigPermission() {
        RequirePermission permission = AdminScanEndpointController.class.getAnnotation(RequirePermission.class);
        assertThat(permission).isNotNull();
        assertThat(permission.value()).containsExactly(RolePermissions.SYSTEM_CONFIG);
        assertThat(RolePermissions.SYSTEM_CONFIG.isGranted(UserRole.SYSTEM_ADMIN)).isTrue();
        assertThat(RolePermissions.SYSTEM_CONFIG.isGranted(UserRole.REVIEWER)).isFalse();
    }

    @Test
    @DisplayName("保存扫描服务传递当前登录操作用户")
    void saveEndpointUsesAuthenticatedOperator() throws Exception {
        AccessPrincipal principal = AccessPrincipal.builder().userId("admin-1").name("系统管理员")
                .permissions(Set.of(RolePermissions.SYSTEM_CONFIG.getCode())).build();
        given(service.saveEndpoint(any(), any())).willReturn(true);
        String body = "{\"name\":\"扫描服务\",\"method\":\"GET\",\"url\":\"https://scan.example.com/run\","
                + "\"timeoutSec\":30,\"retryTimes\":1,\"enabled\":true}";

        mvc.perform(post("/api/v1/admin/scan-endpoints/save")
                        .requestAttr(AccessPrincipalHolder.REQUEST_ATTRIBUTE, principal)
                        .contentType(MediaType.APPLICATION_JSON).content(body))
                .andExpect(status().isOk());

        then(service).should().saveEndpoint(any(), eq(new OperatorInfo("admin-1", "系统管理员")));
    }

    @Test
    @DisplayName("匿名和群组密钥不能修改扫描服务配置")
    void anonymousAndGroupKeyCannotSaveEndpoint() throws Exception {
        String body = "{\"name\":\"扫描服务\",\"method\":\"GET\",\"url\":\"https://scan.example.com/run\","
                + "\"timeoutSec\":30,\"retryTimes\":1,\"enabled\":true}";
        mvc.perform(post("/api/v1/admin/scan-endpoints/save")
                        .contentType(MediaType.APPLICATION_JSON).content(body))
                .andExpect(status().isUnauthorized());

        mvc.perform(post("/api/v1/admin/scan-endpoints/save")
                        .requestAttr(AccessPrincipalHolder.REQUEST_ATTRIBUTE, AccessPrincipal.groupKey("group-1"))
                        .contentType(MediaType.APPLICATION_JSON).content(body))
                .andExpect(status().isForbidden()).andExpect(jsonPath("$.code").value(10003));

        then(service).should(never()).saveEndpoint(any(), any());
    }
}
