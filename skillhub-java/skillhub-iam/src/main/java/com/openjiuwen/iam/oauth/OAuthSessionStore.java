package com.openjiuwen.iam.oauth;

import com.openjiuwen.iam.config.OAuthProperties;
import com.openjiuwen.common.enums.OAuthProvider;
import com.openjiuwen.common.redis.RedisClient;
import com.openjiuwen.common.redis.RedisKeyConstants;
import org.springframework.stereotype.Component;

import java.util.regex.Pattern;

/**
 * OAuth 一次性会话存储。
 *
 * <p>对应 Python 工程的 {@code oauth_session} pending 机制：回调成功后把站内令牌与用户信息
 * 写入一次性会话并重定向前端，前端再用会话 id 兑换站内令牌，避免令牌出现在 URL 或日志中。
 * key 规范为 {@code skillhub:auth:oauth:session:{provider}:{session}}，TTL 由
 * {@code skillhub.oauth.session-ttl} 控制，默认 2 分钟。
 */
@Component
public class OAuthSessionStore {

    /** 会话 id 随机字节数：与 Python token_urlsafe(24) 一致，生成 32 位 URL 安全字符串 */
    private static final int SESSION_BYTE_LENGTH = 24;

    /** 会话 id 可接受的字符范围与长度，避免畸形值进入 Redis key */
    private static final Pattern SESSION_PATTERN = Pattern.compile("^[A-Za-z0-9_-]{8,256}$");

    private final RedisClient redisClient;

    private final OAuthProperties oauthProperties;

    /**
     * 构造会话存储。
     *
     * @param redisClient     Redis 客户端
     * @param oauthProperties OAuth 配置
     */
    public OAuthSessionStore(RedisClient redisClient, OAuthProperties oauthProperties) {
        this.redisClient = redisClient;
        this.oauthProperties = oauthProperties;
    }

    /**
     * 生成并保存一次性会话。
     *
     * @param provider 登录来源
     * @param record   会话记录
     * @return 会话 id
     */
    public String create(OAuthProvider provider, OAuthSessionRecord record) {
        if (provider == null || record == null) {
            throw new IllegalArgumentException("OAuth provider 与会话记录不能为空");
        }
        String session = SecureTokenGenerator.generate(SESSION_BYTE_LENGTH);
        redisClient.setObject(sessionKey(provider, session), record, oauthProperties.getSessionTtl());
        return session;
    }

    /**
     * 校验并消费一次性会话：原子读取并删除，不存在、格式非法或厂商不匹配时返回 null。
     *
     * @param provider 登录来源
     * @param session  会话 id
     * @return 会话记录；无效时返回 null
     */
    public OAuthSessionRecord consume(OAuthProvider provider, String session) {
        if (provider == null || session == null || !SESSION_PATTERN.matcher(session).matches()) {
            return null;
        }
        OAuthSessionRecord record = redisClient.getAndDeleteObject(sessionKey(provider, session),
                OAuthSessionRecord.class);
        if (record == null) {
            return null;
        }
        if (!provider.getCode().equals(record.getProvider())) {
            return null;
        }
        return record;
    }

    /**
     * 生成会话的 Redis key。
     *
     * @param provider 登录来源
     * @param session  会话 id
     * @return Redis key
     */
    private String sessionKey(OAuthProvider provider, String session) {
        return RedisKeyConstants.AUTH_OAUTH_SESSION_PREFIX + provider.getCode() + ":" + session;
    }
}
