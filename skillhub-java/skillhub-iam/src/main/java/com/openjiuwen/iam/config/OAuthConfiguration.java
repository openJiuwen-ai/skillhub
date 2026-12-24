package com.openjiuwen.iam.config;

import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.client.SimpleClientHttpRequestFactory;
import org.springframework.web.client.RestClient;

/**
 * OAuth 相关配置装配：启用 {@link OAuthProperties} 配置绑定与带超时的 OAuth HTTP 客户端。
 */
@Configuration
@EnableConfigurationProperties(OAuthProperties.class)
public class OAuthConfiguration {

    /** 连接第三方 OAuth 服务的超时（毫秒） */
    private static final int CONNECT_TIMEOUT_MS = 10_000;

    /** 读取第三方 OAuth 响应的超时（毫秒），对应 Python 的 30 秒换令牌超时 */
    private static final int READ_TIMEOUT_MS = 30_000;

    /**
     * OAuth 专用 RestClient：调用第三方换令牌与用户信息接口，设置连接/读取超时。
     *
     * @param builder Spring Boot 自动配置的 RestClient 构建器
     * @return OAuth 专用 RestClient
     */
    @Bean("oauthRestClient")
    public RestClient oauthRestClient(RestClient.Builder builder) {
        SimpleClientHttpRequestFactory requestFactory = new SimpleClientHttpRequestFactory();
        requestFactory.setConnectTimeout(CONNECT_TIMEOUT_MS);
        requestFactory.setReadTimeout(READ_TIMEOUT_MS);
        return builder.requestFactory(requestFactory).build();
    }
}
