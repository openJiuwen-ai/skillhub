package com.openjiuwen.iam.oauth;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

/**
 * 第三方 OAuth 用户资料视图。
 *
 * <p>只保留站内用户表需要的字段；头像不落库，前端使用名称首字符生成。
 */
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class OAuthUserProfile {

    /** 第三方平台内的用户唯一标识 */
    private String providerUserId;

    /** 第三方平台登录名 */
    private String login;

    /** 显示名 */
    private String name;

    /** 邮箱，可为空 */
    private String email;
}
