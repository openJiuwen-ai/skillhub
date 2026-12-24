package com.openjiuwen.common.enums;

import com.fasterxml.jackson.annotation.JsonCreator;
import com.fasterxml.jackson.annotation.JsonValue;
import lombok.Getter;

import java.util.Collections;
import java.util.EnumSet;
import java.util.LinkedHashSet;
import java.util.Set;

/**
 * 角色权限矩阵，定义各角色拥有的权限码。
 *
 * <p>权限码与角色授权关系由本枚举统一维护。
 */
@Getter
public enum RolePermissions implements StringCodeEnum {

    /** 登录用户浏览公开市场；不赋予私有资产或草稿的查看权限。 */
    ASSET_VIEW("asset.view", "浏览公开资产市场", allRoles()),
    ASSET_PUBLISH("asset.publish", "发布自己的资产", allRoles()),
    ASSET_MANAGE_OWN("asset.manage_own", "管理自己的资产", allRoles()),
    MODERATION_REVIEW("moderation.review", "审核队列/通过/驳回",
            EnumSet.of(UserRole.REVIEWER, UserRole.SYSTEM_ADMIN)),
    GROUP_MANAGE("group.manage", "自己创建的群组", allRoles()),
    GROUP_KEY_MANAGE("group.key.manage", "自己群组的密钥", allRoles()),
    USER_MANAGE("user.manage", "用户/角色/停用", EnumSet.of(UserRole.SYSTEM_ADMIN)),
    SYSTEM_CONFIG("system.config", "开关/扫描服务", EnumSet.of(UserRole.SYSTEM_ADMIN)),
    REVIEW_FLOW_MANAGE("review_flow.manage", "审核流程配置", EnumSet.of(UserRole.REVIEWER, UserRole.SYSTEM_ADMIN)),
    AUDIT_VIEW("audit.view", "审计查询", EnumSet.of(UserRole.REVIEWER, UserRole.SYSTEM_ADMIN)),
    AUDIT_EXPORT("audit.export", "审计导出", EnumSet.of(UserRole.REVIEWER, UserRole.SYSTEM_ADMIN)),
    STATS_VIEW("stats.view", "统计看板", EnumSet.of(UserRole.REVIEWER, UserRole.SYSTEM_ADMIN));

    /** 权限码 */
    @JsonValue
    private final String code;

    /** 中文说明 */
    private final String label;

    /** 拥有该权限的角色集合 */
    private final Set<UserRole> allowedRoles;

    /**
     * 构造权限枚举。
     *
     * @param code         权限码
     * @param label        中文说明
     * @param allowedRoles 允许的角色集合
     */
    RolePermissions(String code, String label, Set<UserRole> allowedRoles) {
        this.code = code;
        this.label = label;
        this.allowedRoles = Collections.unmodifiableSet(allowedRoles);
    }

    /**
     * 按对外字符串编码反序列化。
     *
     * @param code 权限码
     * @return 权限枚举
     */
    @JsonCreator
    public static RolePermissions fromCode(String code) {
        return StringCodeEnums.fromCode(RolePermissions.class, code);
    }

    /**
     * 判断角色是否拥有该权限。
     *
     * @param role 角色
     * @return 有权限返回 true
     */
    public boolean isGranted(UserRole role) {
        return role != null && allowedRoles.contains(role);
    }

    /**
     * 获取指定角色的全部权限码。
     *
     * @param role 角色
     * @return 权限码集合（不可变）
     */
    public static Set<String> codesOf(UserRole role) {
        if (role == null) {
            return Collections.emptySet();
        }
        Set<String> result = new LinkedHashSet<>();
        for (RolePermissions permission : values()) {
            if (permission.isGranted(role)) {
                result.add(permission.getCode());
            }
        }
        return Collections.unmodifiableSet(result);
    }

    /**
     * 获取全部角色集合，供全部角色均拥有的权限复用。
     *
     * @return 全部角色集合
     */
    private static Set<UserRole> allRoles() {
        return EnumSet.allOf(UserRole.class);
    }
}
