package com.openjiuwen.governance.service;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.openjiuwen.common.data.entity.SiteConfig;
import com.openjiuwen.common.data.service.SiteConfigService;
import com.openjiuwen.governance.config.SiteConfigProperties;
import com.openjiuwen.governance.dto.SiteConfigResponse;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.core.env.Environment;
import org.springframework.stereotype.Service;
import org.springframework.util.StringUtils;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * 公开站点配置查询服务。
 *
 * <p>只读取白名单中的非敏感键；读取优先级为 {@code site_config} 表 > 环境变量 > 代码默认值。
 * 结果缓存 30 秒，数据库读取失败时回退环境变量/默认值，避免前端运行时配置接口不可用。
 */
@Service
public class SiteConfigQueryService {

    private static final Logger log = LoggerFactory.getLogger(SiteConfigQueryService.class);

    /** 进程内配置缓存有效期（毫秒） */
    private static final long CACHE_TTL_MS = 30_000L;

    private static final String KEY_PLAYGROUND = "playground_enabled";
    private static final String KEY_GITHUB_STAR = "github_star_enabled";
    private static final String KEY_RECOMMENDER = "recommender_enabled";
    private static final String KEY_CLAWHUB = "clawhub_compat_enabled";
    private static final String KEY_GITCODE_OAUTH = "gitcode_oauth_enabled";
    private static final String KEY_GITHUB_OAUTH = "github_oauth_enabled";
    private static final String KEY_AGENTOS_OAUTH = "agentos_oauth_enabled";
    private static final String KEY_REC_TOP_K = "rec_list_top_k";
    private static final String KEY_HOT_TOP_K = "hot_list_top_k";
    private static final String KEY_RRF_K = "retrieval_rrf_k";
    private static final String KEY_RRF_BM25_WEIGHT = "retrieval_rrf_bm25_weight";

    /** 允许公开的配置键白名单；敏感配置即使存在也不会进入响应 */
    private static final Set<String> PUBLIC_KEYS = Set.of(
            KEY_PLAYGROUND, KEY_GITHUB_STAR, KEY_RECOMMENDER, KEY_CLAWHUB,
            KEY_GITCODE_OAUTH, KEY_GITHUB_OAUTH, KEY_AGENTOS_OAUTH,
            KEY_REC_TOP_K, KEY_HOT_TOP_K, KEY_RRF_K, KEY_RRF_BM25_WEIGHT);

    private final SiteConfigService siteConfigService;

    private final SiteConfigProperties siteConfigProperties;

    private final Environment environment;

    private final ObjectMapper objectMapper;

    private volatile SiteConfigResponse cached;

    private volatile long cacheExpiresAt;

    /**
     * 构造站点配置查询服务。
     *
     * @param siteConfigService    共享站点配置表级服务
     * @param siteConfigProperties 环境变量与默认值
     * @param environment          环境变量读取器（OAuth 开关回退）
     * @param objectMapper         JSON 解析器
     */
    public SiteConfigQueryService(SiteConfigService siteConfigService,
                                  SiteConfigProperties siteConfigProperties,
                                  Environment environment,
                                  ObjectMapper objectMapper) {
        this.siteConfigService = siteConfigService;
        this.siteConfigProperties = siteConfigProperties;
        this.environment = environment;
        this.objectMapper = objectMapper;
    }

    /**
     * 查询公开站点配置。
     *
     * @return 公开配置
     */
    public SiteConfigResponse getPublicConfig() {
        long now = System.currentTimeMillis();
        SiteConfigResponse snapshot = cached;
        if (snapshot != null && now < cacheExpiresAt) {
            return snapshot;
        }
        synchronized (this) {
            now = System.currentTimeMillis();
            snapshot = cached;
            if (snapshot != null && now < cacheExpiresAt) {
                return snapshot;
            }
            snapshot = buildResponse(loadConfigValues());
            cached = snapshot;
            cacheExpiresAt = now + CACHE_TTL_MS;
            return snapshot;
        }
    }

    /**
     * 失效公开配置缓存；后续保存配置接口在修改后调用。
     */
    public void invalidateCache() {
        cached = null;
        cacheExpiresAt = 0L;
    }

    /**
     * 读取白名单配置键的原始 JSON 值。
     *
     * @return 配置键到 JSON 文本的映射
     */
    private Map<String, String> loadConfigValues() {
        Map<String, String> values = new HashMap<>();
        try {
            List<SiteConfig> rows = siteConfigService.list();
            if (rows == null) {
                return values;
            }
            for (SiteConfig row : rows) {
                if (row != null && PUBLIC_KEYS.contains(row.getConfigKey())) {
                    values.put(row.getConfigKey(), row.getConfigValue());
                }
            }
        } catch (RuntimeException ex) {
            log.warn("读取站点配置失败，使用环境变量/默认值", ex);
        }
        return values;
    }

    /**
     * 按优先级构造公开配置响应。
     *
     * @param values 数据库配置值
     * @return 公开配置
     */
    private SiteConfigResponse buildResponse(Map<String, String> values) {
        double bm25 = doubleValue(values, KEY_RRF_BM25_WEIGHT,
                siteConfigProperties.getRetrievalRrfBm25Weight());
        return SiteConfigResponse.builder()
                .playgroundEnabled(booleanValue(values, KEY_PLAYGROUND,
                        siteConfigProperties.isPlaygroundEnabled()))
                .githubStarEnabled(booleanValue(values, KEY_GITHUB_STAR,
                        siteConfigProperties.isGithubStarEnabled()))
                .recommenderEnabled(booleanValue(values, KEY_RECOMMENDER,
                        siteConfigProperties.isRecommenderEnabled()))
                .clawhubCompatEnabled(booleanValue(values, KEY_CLAWHUB,
                        siteConfigProperties.isClawhubCompatEnabled()))
                .gitcodeOauthEnabled(booleanValue(values, KEY_GITCODE_OAUTH, oauthEnabled("gitcode")))
                .githubOauthEnabled(booleanValue(values, KEY_GITHUB_OAUTH, oauthEnabled("github")))
                .agentosOauthEnabled(booleanValue(values, KEY_AGENTOS_OAUTH, oauthEnabled("agentos")))
                .recListTopK(intValue(values, KEY_REC_TOP_K, siteConfigProperties.getRecListTopK()))
                .hotListTopK(intValue(values, KEY_HOT_TOP_K, siteConfigProperties.getHotListTopK()))
                .retrievalRrfK(intValue(values, KEY_RRF_K, siteConfigProperties.getRetrievalRrfK()))
                .retrievalRrfBm25Weight(bm25)
                // 向量权重自动取补数，保留 4 位小数，避免浮点尾差
                .retrievalRrfVectorWeight(Math.round((1.0 - bm25) * 10_000.0) / 10_000.0)
                .build();
    }

    /**
     * 读取布尔配置。
     *
     * @param values       数据库值
     * @param key          配置键
     * @param defaultValue 默认值
     * @return 布尔值
     */
    private boolean booleanValue(Map<String, String> values, String key, boolean defaultValue) {
        JsonNode node = readNode(values.get(key), key);
        if (node == null || node.isNull()) {
            return defaultValue;
        }
        if (node.isBoolean()) {
            return node.asBoolean();
        }
        if (node.isNumber()) {
            return node.asInt() != 0;
        }
        if (node.isTextual()) {
            String text = node.asText().trim();
            if ("true".equalsIgnoreCase(text) || "1".equals(text)) {
                return true;
            }
            if ("false".equalsIgnoreCase(text) || "0".equals(text)) {
                return false;
            }
        }
        return defaultValue;
    }

    /**
     * 读取整数配置。
     *
     * @param values       数据库值
     * @param key          配置键
     * @param defaultValue 默认值
     * @return 整数值
     */
    private int intValue(Map<String, String> values, String key, int defaultValue) {
        JsonNode node = readNode(values.get(key), key);
        if (node == null || node.isNull()) {
            return defaultValue;
        }
        if (node.isNumber()) {
            return node.asInt();
        }
        if (node.isTextual()) {
            try {
                return Integer.parseInt(node.asText().trim());
            } catch (NumberFormatException ex) {
                log.warn("站点配置 {} 不是合法整数，使用默认值", key);
            }
        }
        return defaultValue;
    }

    /**
     * 读取浮点配置。
     *
     * @param values       数据库值
     * @param key          配置键
     * @param defaultValue 默认值
     * @return 浮点值
     */
    private double doubleValue(Map<String, String> values, String key, double defaultValue) {
        JsonNode node = readNode(values.get(key), key);
        if (node == null || node.isNull()) {
            return defaultValue;
        }
        if (node.isNumber()) {
            return node.asDouble();
        }
        if (node.isTextual()) {
            try {
                return Double.parseDouble(node.asText().trim());
            } catch (NumberFormatException ex) {
                log.warn("站点配置 {} 不是合法数值，使用默认值", key);
            }
        }
        return defaultValue;
    }

    /**
     * 解析配置 JSON。
     *
     * @param raw 原始值
     * @param key 配置键（仅用于日志）
     * @return JSON 节点；空值或解析失败返回 null
     */
    private JsonNode readNode(String raw, String key) {
        if (!StringUtils.hasText(raw)) {
            return null;
        }
        try {
            return objectMapper.readTree(raw);
        } catch (JsonProcessingException ex) {
            log.warn("站点配置 {} JSON 解析失败，使用默认值", key);
            return null;
        }
    }

    /**
     * 读取 OAuth 登录方式环境开关。
     *
     * @param provider OAuth 厂商编码
     * @return 是否启用
     */
    private boolean oauthEnabled(String provider) {
        return Boolean.TRUE.equals(environment.getProperty(
                "skillhub.oauth." + provider + ".enabled", Boolean.class, Boolean.FALSE));
    }
}
