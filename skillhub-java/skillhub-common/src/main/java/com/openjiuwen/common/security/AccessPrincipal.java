package com.openjiuwen.common.security;

import com.openjiuwen.common.enums.RolePermissions;
import com.openjiuwen.common.enums.UserRole;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.util.Collections;
import java.util.Set;

/**
 * 资源访问判定主体。
 *
 * <p>由认证拦截器或内部调用方构建，描述本次访问的用户/群组密钥及其角色与功能权限码；
 * 与认证模块的 {@code AuthContext} 解耦，供各业务模块通过公共契约调用 AccessEvaluator。
 */
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class AccessPrincipal {

    /** 站内用户 ID；匿名或群组密钥访问时为空 */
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

    /** 用户角色；匿名/群组密钥访问时为空 */
    private UserRole role;

    /** 当前角色拥有的权限码集合 */
    @Builder.Default
    private Set<String> permissions = Collections.emptySet();

    /** 群组访问密钥对应的群组 ID；使用群组密钥访问时非空 */
    private String groupKeyGroupId;

    /**
     * 是否匿名主体。
     *
     * @return 无用户且无群组密钥时返回 true
     */
    public boolean isAnonymous() {
        return !hasText(userId) && !hasText(groupKeyGroupId);
    }

    /**
     * 是否使用群组访问密钥访问。
     *
     * @return 群组密钥群组 ID 非空时返回 true
     */
    public boolean isGroupKey() {
        return hasText(groupKeyGroupId);
    }

    /**
     * 是否为登录用户。
     *
     * @return 用户 ID 非空时返回 true
     */
    public boolean isUser() {
        return hasText(userId);
    }

    /**
     * 是否系统管理员。
     *
     * @return 角色为 SYSTEM_ADMIN 时返回 true
     */
    public boolean isSystemAdmin() {
        return role == UserRole.SYSTEM_ADMIN;
    }

    /**
     * 判断是否拥有指定权限码。
     *
     * @param permission 权限枚举
     * @return 拥有返回 true
     */
    public boolean hasPermission(RolePermissions permission) {
        return permission != null && permissions != null && permissions.contains(permission.getCode());
    }

    /**
     * 判断是否拥有指定权限码。
     *
     * @param permissionCode 权限码
     * @return 拥有返回 true
     */
    public boolean hasPermission(String permissionCode) {
        return hasText(permissionCode) && permissions != null && permissions.contains(permissionCode);
    }

    /**
     * 构造匿名主体。
     *
     * @return 匿名主体
     */
    public static AccessPrincipal anonymous() {
        return AccessPrincipal.builder().build();
    }

    /**
     * 构造群组密钥主体。
     *
     * @param groupId 群组访问密钥对应的群组 ID
     * @return 群组密钥主体
     */
    public static AccessPrincipal groupKey(String groupId) {
        return AccessPrincipal.builder().groupKeyGroupId(groupId).build();
    }

    /**
     * 判断文本是否非空（去空白后）。
     *
     * @param value 文本
     * @return 非空返回 true
     */
    private static boolean hasText(String value) {
        return value != null && !value.trim().isEmpty();
    }
}
