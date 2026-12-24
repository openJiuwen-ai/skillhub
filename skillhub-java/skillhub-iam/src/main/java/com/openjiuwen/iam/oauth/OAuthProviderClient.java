package com.openjiuwen.iam.oauth;

import com.openjiuwen.iam.config.OAuthProperties;
import com.openjiuwen.common.enums.OAuthProvider;
import com.openjiuwen.common.error.BizException;
import com.openjiuwen.common.error.CommonErrorCode;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.core.ParameterizedTypeReference;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.stereotype.Component;
import org.springframework.util.LinkedMultiValueMap;
import org.springframework.util.MultiValueMap;
import org.springframework.util.StringUtils;
import org.springframework.web.client.ResourceAccessException;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientException;
import org.springframework.web.client.RestClientResponseException;
import org.springframework.web.util.UriComponentsBuilder;

import java.nio.charset.StandardCharsets;
import java.util.Map;

/**
 * OAuth 厂商 HTTP 调用客户端：授权码换令牌、拉取用户资料。
 *
 * <p>对应 Python 工程 {@code oauth_provider.py} 的 token 交换与 {@code oauth_user_profile.py}：
 * GitCode 用户信息走 query 参数 access_token，GitHub / AgentOS 走 Bearer 头。
 * 第三方 access_token 只在本类与调用链内短暂使用，不落库、不写日志。
 */
@Component
public class OAuthProviderClient {

    private static final Logger log = LoggerFactory.getLogger(OAuthProviderClient.class);

    /** GitHub 用户信息接口要求的 Accept 头 */
    private static final MediaType GITHUB_ACCEPT = MediaType.parseMediaType("application/vnd.github+json");

    private final OAuthProperties oauthProperties;

    private final RestClient restClient;

    /**
     * 构造厂商客户端。
     *
     * @param oauthProperties OAuth 配置
     * @param restClient      带超时的 OAuth HTTP 客户端
     */
    public OAuthProviderClient(OAuthProperties oauthProperties,
                               @Qualifier("oauthRestClient") RestClient restClient) {
        this.oauthProperties = oauthProperties;
        this.restClient = restClient;
    }

    /**
     * 使用授权码换取第三方 access_token。
     *
     * @param provider 登录来源
     * @param code     厂商回调返回的授权码
     * @return 第三方 access_token
     */
    public String exchangeCode(OAuthProvider provider, String code) {
        OAuthProperties.Provider config = oauthProperties.provider(provider);
        String label = provider.getLabel();
        if (!StringUtils.hasText(config.getTokenUrl())) {
            throw new BizException(CommonErrorCode.SERVICE_UNAVAILABLE, label + " OAuth 换取令牌地址未配置");
        }
        MultiValueMap<String, String> form = new LinkedMultiValueMap<>();
        form.add("grant_type", "authorization_code");
        form.add("code", code);
        form.add("client_id", config.getClientId());
        form.add("client_secret", config.getClientSecret());
        form.add("redirect_uri", config.getRedirectUri());
        try {
            Map<String, Object> body = restClient.post()
                    .uri(config.getTokenUrl())
                    .contentType(MediaType.APPLICATION_FORM_URLENCODED)
                    .accept(provider == OAuthProvider.GITHUB ? GITHUB_ACCEPT : MediaType.APPLICATION_JSON)
                    .body(form)
                    .retrieve()
                    .body(new ParameterizedTypeReference<Map<String, Object>>() {
                    });
            String accessToken = body == null ? null : asText(body.get("access_token"));
            if (!StringUtils.hasText(accessToken)) {
                throw new BizException(CommonErrorCode.SERVICE_UNAVAILABLE, label + " 未返回 access_token");
            }
            return accessToken;
        } catch (RestClientResponseException ex) {
            log.warn("OAuth 换取令牌失败 provider={}, status={}", provider.getCode(),
                    ex.getStatusCode().value());
            throw new BizException(CommonErrorCode.SERVICE_UNAVAILABLE, label + " 换取访问令牌失败，请稍后重试");
        } catch (ResourceAccessException ex) {
            log.warn("OAuth 换取令牌请求异常 provider={}, exception={}", provider.getCode(),
                    ex.getClass().getSimpleName());
            throw new BizException(CommonErrorCode.SERVICE_UNAVAILABLE, "连接 " + label + " 失败，请检查网络");
        } catch (RestClientException ex) {
            log.warn("OAuth 换取令牌响应解析失败 provider={}, exception={}", provider.getCode(),
                    ex.getClass().getSimpleName());
            throw new BizException(CommonErrorCode.SERVICE_UNAVAILABLE, label + " 换取访问令牌失败，请稍后重试");
        } catch (IllegalArgumentException ex) {
            log.warn("OAuth 换取令牌地址不合法 provider={}", provider.getCode());
            throw new BizException(CommonErrorCode.SERVICE_UNAVAILABLE, label + " OAuth 配置不合法");
        }
    }

    /**
     * 使用第三方 access_token 拉取用户资料。
     *
     * @param provider    登录来源
     * @param accessToken 第三方 access_token
     * @return 用户资料
     */
    public OAuthUserProfile fetchUserProfile(OAuthProvider provider, String accessToken) {
        OAuthProperties.Provider config = oauthProperties.provider(provider);
        String label = provider.getLabel();
        if (!StringUtils.hasText(config.getUserInfoUrl())) {
            throw new BizException(CommonErrorCode.SERVICE_UNAVAILABLE, label + " OAuth 用户信息地址未配置");
        }
        Map<String, Object> body;
        try {
            if (provider == OAuthProvider.GITCODE) {
                // GitCode Open API 通过 query 参数 access_token 鉴权
                String url = UriComponentsBuilder.fromUriString(config.getUserInfoUrl())
                        .queryParam("access_token", accessToken)
                        .build()
                        .encode(StandardCharsets.UTF_8)
                        .toUriString();
                body = restClient.get()
                        .uri(url)
                        .accept(MediaType.APPLICATION_JSON)
                        .retrieve()
                        .body(new ParameterizedTypeReference<Map<String, Object>>() {
                        });
            } else {
                // GitHub / AgentOS 使用 Bearer 头
                MediaType accept = provider == OAuthProvider.GITHUB ? GITHUB_ACCEPT : MediaType.APPLICATION_JSON;
                body = restClient.get()
                        .uri(config.getUserInfoUrl())
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + accessToken)
                        .accept(accept)
                        .retrieve()
                        .body(new ParameterizedTypeReference<Map<String, Object>>() {
                        });
            }
        } catch (RestClientResponseException ex) {
            log.warn("OAuth 拉取用户资料失败 provider={}, status={}", provider.getCode(),
                    ex.getStatusCode().value());
            throw new BizException(CommonErrorCode.SERVICE_UNAVAILABLE, "获取 " + label + " 用户信息失败");
        } catch (ResourceAccessException ex) {
            log.warn("OAuth 拉取用户资料请求异常 provider={}, exception={}", provider.getCode(),
                    ex.getClass().getSimpleName());
            throw new BizException(CommonErrorCode.SERVICE_UNAVAILABLE, "连接 " + label + " 失败，请检查网络");
        } catch (RestClientException ex) {
            log.warn("OAuth 拉取用户资料响应解析失败 provider={}, exception={}", provider.getCode(),
                    ex.getClass().getSimpleName());
            throw new BizException(CommonErrorCode.SERVICE_UNAVAILABLE, "获取 " + label + " 用户信息失败");
        } catch (IllegalArgumentException ex) {
            log.warn("OAuth 用户信息地址不合法 provider={}", provider.getCode());
            throw new BizException(CommonErrorCode.SERVICE_UNAVAILABLE, label + " OAuth 配置不合法");
        }

        // GitCode 业务错误会以 HTTP 200 + error_code 返回
        if (body == null || (provider == OAuthProvider.GITCODE && body.get("error_code") != null)) {
            throw new BizException(CommonErrorCode.SERVICE_UNAVAILABLE, "获取 " + label + " 用户信息失败");
        }
        String providerUserId = asText(body.get("id"));
        if (!StringUtils.hasText(providerUserId)) {
            throw new BizException(CommonErrorCode.SERVICE_UNAVAILABLE, label + " 用户信息缺少 id");
        }
        String login = firstText(body.get("login"), body.get("username"), providerUserId);
        String name = firstText(body.get("name"), login);
        return OAuthUserProfile.builder()
                .providerUserId(providerUserId)
                .login(login)
                .name(name)
                .email(asText(body.get("email")))
                .build();
    }

    /**
     * 依次取第一个非空文本。
     *
     * @param values 候选值
     * @return 第一个非空文本；全部为空返回 null
     */
    private static String firstText(Object... values) {
        for (Object value : values) {
            String text = asText(value);
            if (text != null) {
                return text;
            }
        }
        return null;
    }

    /**
     * 将 JSON 值转为去空白文本，空值返回 null。
     *
     * @param value JSON 值
     * @return 文本或 null
     */
    private static String asText(Object value) {
        if (value == null) {
            return null;
        }
        String text = String.valueOf(value).trim();
        return text.isEmpty() ? null : text;
    }
}
