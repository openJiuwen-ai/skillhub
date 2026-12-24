package com.openjiuwen.iam.cache;

import com.openjiuwen.common.redis.RedisClient;
import com.openjiuwen.common.redis.RedisKeyConstants;
import com.openjiuwen.common.redis.RedisTtl;
import org.springframework.stereotype.Component;
import org.springframework.util.StringUtils;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Duration;
import java.util.Collection;
import java.util.HexFormat;

/**
 * 登录令牌认证缓存。
 *
 * <p>key 为 {@code skillhub:auth:token:{sha256(token)}}，TTL 固定 7 天且每次命中刷新（7 天空闲失效），
 * value 为 {@link AuthCacheEntry}（用户、角色、权限码与令牌活跃时间）。
 * 登出、停用、角色变更时必须调用 {@link #evict} / {@link #evictTokens} 主动失效。
 */
@Component
public class AuthTokenCacheService {

    /** 认证缓存空闲有效期：7 天 */
    private static final Duration CACHE_TTL = RedisTtl.SEVEN_DAYS;

    /** 哈希算法 */
    private static final String HASH_ALGORITHM = "SHA-256";

    private final RedisClient redisClient;

    /**
     * 构造认证缓存服务。
     *
     * @param redisClient Redis 客户端
     */
    public AuthTokenCacheService(RedisClient redisClient) {
        this.redisClient = redisClient;
    }

    /**
     * 读取认证缓存。
     *
     * @param token 站内令牌原文
     * @return 缓存条目；不存在返回 null
     */
    public AuthCacheEntry get(String token) {
        if (!StringUtils.hasText(token)) {
            return null;
        }
        return redisClient.getObject(cacheKey(token), AuthCacheEntry.class);
    }

    /**
     * 续期缓存 TTL（7 天空闲）。
     *
     * @param token 站内令牌原文
     * @return 续期成功返回 true；key 不存在或已失效返回 false
     */
    public boolean touch(String token) {
        if (!StringUtils.hasText(token)) {
            return false;
        }
        return redisClient.expire(cacheKey(token), CACHE_TTL);
    }

    /**
     * 写入认证缓存。
     *
     * @param token 站内令牌原文
     * @param entry 缓存条目
     */
    public void put(String token, AuthCacheEntry entry) {
        if (!StringUtils.hasText(token) || entry == null) {
            throw new IllegalArgumentException("令牌与缓存条目不能为空");
        }
        redisClient.setObject(cacheKey(token), entry, CACHE_TTL);
    }

    /**
     * 失效单个令牌的认证缓存。
     *
     * @param token 站内令牌原文
     */
    public void evict(String token) {
        if (StringUtils.hasText(token)) {
            redisClient.delete(cacheKey(token));
        }
    }

    /**
     * 批量失效令牌的认证缓存。
     *
     * @param tokens 令牌原文集合
     */
    public void evictTokens(Collection<String> tokens) {
        if (tokens == null || tokens.isEmpty()) {
            return;
        }
        for (String token : tokens) {
            evict(token);
        }
    }

    /**
     * 生成缓存 key：skillhub:auth:token:{sha256(token)}。
     *
     * @param token 令牌原文
     * @return Redis key
     */
    private String cacheKey(String token) {
        return RedisKeyConstants.AUTH_TOKEN_PREFIX + hashToken(token);
    }

    /**
     * 计算令牌 SHA-256 十六进制摘要，避免明文令牌出现在 Redis key 中。
     *
     * @param token 令牌原文
     * @return 64 位小写十六进制摘要
     */
    static String hashToken(String token) {
        try {
            MessageDigest digest = MessageDigest.getInstance(HASH_ALGORITHM);
            return HexFormat.of().formatHex(digest.digest(token.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException ex) {
            throw new IllegalStateException("当前 JDK 不支持 SHA-256", ex);
        }
    }
}
