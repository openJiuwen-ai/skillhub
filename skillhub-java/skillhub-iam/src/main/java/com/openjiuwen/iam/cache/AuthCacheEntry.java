package com.openjiuwen.iam.cache;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.io.Serializable;
import java.time.LocalDateTime;
import java.util.Collections;
import java.util.Set;

/**
 * 登录令牌认证缓存条目。
 *
 * <p>对应设计中的 {@code auth:token:{hash}} 权限缓存：保存用户、角色、权限码及令牌活跃时间，
 * 避免每次请求重复查询 user_tokens / users。缓存命中的内容必须通过登出、停用、角色变更等入口主动失效。
 */
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class AuthCacheEntry implements Serializable {

    private static final long serialVersionUID = 1L;

    /** 登录令牌 ID */
    private String tokenId;

    /** 站内用户 ID */
    private String userId;

    /** 登录来源 */
    private String provider;

    /** 第三方平台内的用户唯一标识 */
    private String providerUserId;

    /** 第三方平台登录名 */
    private String login;

    /** 显示名 */
    private String name;

    /** 邮箱，可为空 */
    private String email;

    /** 角色编码 */
    private String roleCode;

    /** 账号状态 */
    private String status;

    /** 最近活跃时间 */
    private LocalDateTime lastActiveAt;

    /** 当前角色拥有的权限码集合 */
    @Builder.Default
    private Set<String> permissions = Collections.emptySet();
}
