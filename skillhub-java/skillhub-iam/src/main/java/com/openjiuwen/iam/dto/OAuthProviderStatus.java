package com.openjiuwen.iam.dto;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

/**
 * OAuth 登录方式状态。
 *
 * <p>同时描述站点开关与服务端配置完整性：登录页入口按站点开关展示，
 * 管理页可据 {@code configured=false} 对“已启用但未配置”的方式给出提示。
 */
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class OAuthProviderStatus {

    /** 登录来源编码：gitcode / github / agentos */
    private String provider;

    /** 登录来源展示名 */
    private String name;

    /** 站点配置中的登录方式开关 */
    private boolean enabled;

    /** 服务端 OAuth 客户端配置是否完整 */
    private boolean configured;

    /** 是否可发起授权：enabled && configured */
    private boolean ready;
}
