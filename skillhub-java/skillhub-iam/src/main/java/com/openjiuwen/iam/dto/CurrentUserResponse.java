package com.openjiuwen.iam.dto;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.util.Set;

/**
 * 当前用户查询响应。
 *
 * <p>对应 {@code GET /api/v1/auth/me}，返回用户、角色与权限码，供前端路由守卫与按钮显隐使用。
 */
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class CurrentUserResponse {

    /** 用户信息 */
    private UserInfo user;

    /** 角色编码：USER / REVIEWER / SYSTEM_ADMIN */
    private String role;

    /** 当前角色拥有的权限码集合 */
    private Set<String> permissions;

    /**
     * 当前登录用户信息。
     */
    @Data
    @Builder
    @NoArgsConstructor
    @AllArgsConstructor
    public static class UserInfo {

        /** 站内用户 ID */
        private String userId;

        /** 登录来源：gitcode / github / agentos */
        private String provider;

        /** 第三方平台内的用户唯一标识 */
        private String providerUserId;

        /** 第三方平台登录名 */
        private String login;

        /** 显示名 */
        private String name;

        /** 邮箱，可为空 */
        private String email;

        /** 账号状态：active / disabled */
        private String status;
    }
}
