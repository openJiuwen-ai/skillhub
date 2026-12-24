package com.openjiuwen.iam.oauth;

import com.openjiuwen.iam.config.OAuthProperties;
import com.openjiuwen.common.data.entity.SiteConfig;
import com.openjiuwen.common.data.service.SiteConfigService;
import com.openjiuwen.common.enums.OAuthProvider;
import com.openjiuwen.common.error.BizException;
import com.openjiuwen.common.error.CommonErrorCode;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;
import org.springframework.util.StringUtils;

/**
 * OAuth 厂商配置就绪校验。
 *
 * <p>授权跳转与登录回调共用同一套校验：未启用返回 404，配置不完整返回 503；
 * AgentOS 需要授权、换令牌、用户信息三个端点均配置。
 */
@Component
public class OAuthProviderConfigValidator {

    private static final Logger log = LoggerFactory.getLogger(OAuthProviderConfigValidator.class);

    private final OAuthProperties oauthProperties;

    private final SiteConfigService siteConfigService;

    /**
     * 构造校验器。
     *
     * @param oauthProperties OAuth 配置
     * @param siteConfigService 站点配置表级服务，用于读取登录方式开关
     */
    public OAuthProviderConfigValidator(OAuthProperties oauthProperties,
                                        SiteConfigService siteConfigService) {
        this.oauthProperties = oauthProperties;
        this.siteConfigService = siteConfigService;
    }

    /**
     * 校验厂商 OAuth 是否启用且配置完整。
     *
     * @param provider 登录来源
     * @return 厂商配置
     */
    public OAuthProperties.Provider requireReady(OAuthProvider provider) {
        OAuthProperties.Provider config = oauthProperties.provider(provider);
        String label = provider.getLabel();
        if (!isEnabled(provider)) {
            throw new BizException(CommonErrorCode.NOT_FOUND, label + " OAuth 未启用");
        }
        if (!isConfigured(provider)) {
            throw new BizException(CommonErrorCode.SERVICE_UNAVAILABLE, label + " OAuth 未正确配置");
        }
        return config;
    }

    /**
     * 判断厂商 OAuth 是否已启用。
     *
     * @param provider 登录来源
     * @return 已启用返回 true
     */
    public boolean isEnabled(OAuthProvider provider) {
        return isEnabled(provider, oauthProperties.provider(provider));
    }

    /**
     * 判断厂商 OAuth 客户端配置是否完整。
     *
     * <p>三种方式均需要客户端 ID、客户端密钥与回调地址；AgentOS 还需要授权、换令牌、
     * 用户信息三个端点。只配置客户端 ID 虽然可以打开厂商授权页，但回调换取令牌必然失败，
     * 因此同样视为未配置完整。该判断不包含启用开关，表单页可据此提示“已启用但未配置”。
     *
     * @param provider 登录来源
     * @return 配置完整返回 true
     */
    public boolean isConfigured(OAuthProvider provider) {
        OAuthProperties.Provider config = oauthProperties.provider(provider);
        boolean baseConfigured = StringUtils.hasText(config.getClientId())
                && StringUtils.hasText(config.getClientSecret())
                && StringUtils.hasText(config.getRedirectUri());
        if (provider == OAuthProvider.AGENTOS) {
            // AgentOS 需要授权、换令牌、用户信息三个地址均配置
            return baseConfigured
                    && StringUtils.hasText(config.getAuthorizeUrl())
                    && StringUtils.hasText(config.getTokenUrl())
                    && StringUtils.hasText(config.getUserInfoUrl());
        }
        return baseConfigured;
    }

    /**
     * 读取登录方式开关：site_config 表优先，数据库无配置或读取失败时回退环境变量配置。
     *
     * @param provider 登录来源
     * @param config   OAuth 环境配置
     * @return 是否启用
     */
    private boolean isEnabled(OAuthProvider provider, OAuthProperties.Provider config) {
        String key = switch (provider) {
            case GITCODE -> "gitcode_oauth_enabled";
            case GITHUB -> "github_oauth_enabled";
            case AGENTOS -> "agentos_oauth_enabled";
        };
        try {
            SiteConfig row = siteConfigService.getById(key);
            if (row != null && StringUtils.hasText(row.getConfigValue())) {
                Boolean parsed = parseBoolean(row.getConfigValue());
                if (parsed != null) {
                    return parsed;
                }
                log.warn("站点配置 {} 不是合法布尔值，回退 OAuth 环境配置", key);
            }
        } catch (RuntimeException ex) {
            log.warn("读取站点配置 {} 失败，回退 OAuth 环境配置", key, ex);
        }
        return config.isEnabled();
    }

    /**
     * 解析站点配置中的布尔文本。
     *
     * @param raw 原始 JSON 文本
     * @return 布尔值；无法解析返回 null
     */
    private Boolean parseBoolean(String raw) {
        String text = raw.trim();
        if (text.length() >= 2 && text.startsWith("\"") && text.endsWith("\"")) {
            text = text.substring(1, text.length() - 1);
        }
        if ("true".equalsIgnoreCase(text) || "1".equals(text)) {
            return true;
        }
        if ("false".equalsIgnoreCase(text) || "0".equals(text)) {
            return false;
        }
        return null;
    }
}
