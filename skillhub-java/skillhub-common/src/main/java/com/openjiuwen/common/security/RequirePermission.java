package com.openjiuwen.common.security;

import com.openjiuwen.common.enums.RolePermissions;

import java.lang.annotation.Documented;
import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;

/**
 * 标记接口需要具备指定功能权限。
 *
 * <p>可标注在 Controller 类或方法上；value 中的权限码全部满足才允许访问。
 * 权限由用户角色通过 {@link RolePermissions} 派生，未登录或权限不足分别返回 401 / 403。
 */
@Documented
@Target({ElementType.TYPE, ElementType.METHOD})
@Retention(RetentionPolicy.RUNTIME)
public @interface RequirePermission {

    /**
     * 接口要求的权限码（全部满足）。
     *
     * @return 权限码数组
     */
    RolePermissions[] value();
}
