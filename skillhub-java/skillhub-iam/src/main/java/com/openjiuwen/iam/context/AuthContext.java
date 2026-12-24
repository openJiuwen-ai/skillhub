package com.openjiuwen.iam.context;

import com.openjiuwen.iam.entity.UserTokens;
import com.openjiuwen.common.data.entity.Users;
import com.openjiuwen.common.enums.RolePermissions;
import com.openjiuwen.common.enums.UserRole;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Getter;

import java.util.Set;

/**
 * 当前请求的登录身份与权限上下文。
 *
 * <p>由 {@code AuthService#authenticate} 在登录令牌校验通过后构建，供当前用户查询与后续鉴权拦截器 /
 * AccessEvaluator 复用；包含站内用户、登录令牌、角色与权限码。使用群组访问密钥访问时，
 * 该上下文只携带 {@code groupKeyGroupId}，不含用户与角色，权限码为空集合。
 */
@Getter
@Builder
@AllArgsConstructor
public class AuthContext {

    /** 站内用户 */
    private final Users user;

    /** 登录令牌行 */
    private final UserTokens token;

    /** 角色枚举；角色编码非法时为 null */
    private final UserRole role;

    /** 当前角色拥有的权限码集合（不可变） */
    private final Set<String> permissions;

    /** 群组访问密钥对应的群组 ID；使用群组密钥访问时非空 */
    private final String groupKeyGroupId;

    /**
     * 兼容原四参数构造器的构造方法。
     *
     * @param user        站内用户
     * @param token       登录令牌行
     * @param role        角色枚举
     * @param permissions 权限码集合
     */
    public AuthContext(Users user, UserTokens token, UserRole role, Set<String> permissions) {
        this(user, token, role, permissions, null);
    }

    /**
     * 判断当前请求是否使用群组访问密钥访问。
     *
     * @return 群组密钥对应群组 ID 非空返回 true
     */
    public boolean isGroupKey() {
        return groupKeyGroupId != null && !groupKeyGroupId.trim().isEmpty();
    }

    /**
     * 判断当前身份是否拥有指定权限。
     *
     * @param permission 权限枚举
     * @return 拥有返回 true
     */
    public boolean hasPermission(RolePermissions permission) {
        return permission != null && permissions != null && permissions.contains(permission.getCode());
    }

    /**
     * 获取用户 ID。
     *
     * @return 站内用户 ID
     */
    public String getUserId() {
        return user == null ? null : user.getUserId();
    }

    /**
     * 获取角色编码。
     *
     * @return 角色编码；角色非法时返回用户表原始值
     */
    public String getRoleCode() {
        if (role != null) {
            return role.getCode();
        }
        return user == null ? null : user.getRoleCode();
    }

}
