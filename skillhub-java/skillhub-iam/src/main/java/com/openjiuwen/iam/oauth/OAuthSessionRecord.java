package com.openjiuwen.iam.oauth;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.io.Serializable;

/**
 * OAuth 一次性会话记录。
 *
 * <p>回调成功后写入 Redis（TTL 默认 2 分钟），前端使用 {@code oauth_session} 一次性兑换站内令牌。
 * 记录中的 accessToken 是站内登录令牌（user_tokens.token），不是第三方 access_token；
 * 第三方令牌只在回调内短暂使用，用完即弃、不落库。
 */
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class OAuthSessionRecord implements Serializable {

    private static final long serialVersionUID = 1L;

    /** 登录来源编码 */
    private String provider;

    /** 站内登录令牌 */
    private String accessToken;

    /** 令牌类型，统一为 bearer */
    private String tokenType;

    /** 站内用户信息 */
    private OAuthSessionUser user;
}
