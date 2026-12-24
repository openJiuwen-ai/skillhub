package com.openjiuwen.common.security;

import com.openjiuwen.common.enums.RolePermissions;

/** 登录用户入口共享授权契约，身份来自认证解析器，角色由auth模块每次回表核对。 */
public interface SystemPermissionEvaluator {
    /** 未登录抛401，停用或失效身份抛401，有效身份缺少权限抛403。 */
    void require(ArtifactPrincipal principal, RolePermissions permission);
}
