package com.openjiuwen.iam.config;

import com.openjiuwen.common.enums.OAuthProvider;
import lombok.Data;
import org.springframework.boot.context.properties.ConfigurationProperties;

import java.time.Duration;

/**
 * OAuth 登录配置，对应 {@code application.yml} 中的 {@code skillhub.oauth.*}。
 *
 * <p>配置项参照 Python 工程 {@code marketplace/plugins_market/core/config.py}，
 * 支持 GitCode / GitHub / AgentOS 三个厂商；敏感项（client-secret）只用于换令牌，
 * 不参与授权跳转地址拼装，也不允许输出到日志。
 */
@Data
@ConfigurationProperties(prefix = "skillhub.oauth")
public class OAuthProperties {

    /**
     * OAuth 回调完成后浏览器回跳的前端地址，前端在该地址下的 /login 接收一次性 oauth_session。
     *
     * <p>第三方 OAuth 应用只登记后端回调地址（{@code redirect-uri}），不登记本地址；本地址仅用于
     * 后端完成 code 换令牌后把浏览器 302 回前端登录页。
     */
    private String frontendOrigin = "http://localhost:9002";

    /** 一次性 state 在 Redis 中的有效期，默认 10 分钟（对应 Python 的 600 秒） */
    private Duration stateTtl = Duration.ofMinutes(10);

    /** 一次性 oauth_session 在 Redis 中的有效期，默认 2 分钟（对应 Python 的 120 秒） */
    private Duration sessionTtl = Duration.ofMinutes(2);

    /**
     * 首个系统管理员的 OAuth 唯一标识，对应环境变量 {@code INITIAL_ADMIN_PROVIDER_ID}。
     *
     * <p>格式为 {@code provider:identifier}，例如 {@code gitcode:gcw_hGvjQBGe}；
     * 其中 identifier 可为第三方 provider_user_id 或 login，也可显式写成
     * {@code provider:id:...} / {@code provider:login:...}。仅在 users 表尚无
     * SYSTEM_ADMIN 时，该账号通过 OAuth 登录才会自动获得系统管理员角色。
     */
    private String initialAdminProviderId = "";

    /** GitCode OAuth 配置 */
    private Provider gitcode = new Provider();

    /** GitHub OAuth 配置 */
    private Provider github = new Provider();

    /** AgentOS OAuth 配置 */
    private Provider agentos = new Provider();

    /**
     * 按登录来源枚举获取对应厂商配置。
     *
     * @param provider 登录来源
     * @return 厂商配置
     */
    public Provider provider(OAuthProvider provider) {
        return switch (provider) {
            case GITCODE -> gitcode;
            case GITHUB -> github;
            case AGENTOS -> agentos;
        };
    }

    /**
     * 单个 OAuth 厂商配置。
     */
    @Data
    public static class Provider {

        /** 是否启用该厂商登录 */
        private boolean enabled;

        /** OAuth 应用 Client ID */
        private String clientId = "";

        /** OAuth 应用 Client Secret，禁止输出到日志 */
        private String clientSecret = "";

        /** 厂商回调地址，对应授权请求参数 redirect_uri */
        private String redirectUri = "";

        /** 授权范围；AgentOS 不使用 scope */
        private String scope = "";

        /** 厂商授权页地址 */
        private String authorizeUrl = "";

        /** 换取访问令牌地址（回调使用，授权跳转前用于配置完整性校验） */
        private String tokenUrl = "";

        /** 获取用户资料地址（回调使用，授权跳转前用于配置完整性校验） */
        private String userInfoUrl = "";
    }
}
