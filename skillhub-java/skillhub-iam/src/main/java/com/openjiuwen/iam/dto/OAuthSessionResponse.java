package com.openjiuwen.iam.dto;

import com.fasterxml.jackson.annotation.JsonProperty;
import com.openjiuwen.iam.oauth.OAuthSessionUser;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

/**
 * OAuth 会话换取响应。
 *
 * <p>字段命名沿用 Python 工程前端的 oauth_session 兑换协议：{@code access_token} 为站内登录令牌，
 * 前端后续以 {@code Authorization: Bearer <access_token>} 访问接口。
 */
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class OAuthSessionResponse {

    /** 登录来源编码 */
    private String provider;

    /** 站内登录令牌 */
    @JsonProperty("access_token")
    private String accessToken;

    /** 令牌类型，统一为 bearer */
    @JsonProperty("token_type")
    private String tokenType;

    /** 站内用户信息 */
    private OAuthSessionUser user;
}
