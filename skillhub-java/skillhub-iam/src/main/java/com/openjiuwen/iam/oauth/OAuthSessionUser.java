package com.openjiuwen.iam.oauth;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.io.Serializable;

/**
 * OAuth 一次性会话中的站内用户信息，供前端登录后展示。
 */
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class OAuthSessionUser implements Serializable {

    private static final long serialVersionUID = 1L;

    /** 站内用户 ID */
    private String id;

    /** 显示名 */
    private String name;

    /** 第三方登录名 */
    private String login;
}
