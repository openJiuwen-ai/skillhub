package com.openjiuwen.iam.oauth;

import com.openjiuwen.iam.config.OAuthProperties;
import com.openjiuwen.common.enums.OAuthProvider;
import com.openjiuwen.common.redis.RedisClient;
import com.openjiuwen.common.redis.RedisKeyConstants;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

import java.util.regex.Pattern;

/**
 * OAuth state 一次性存储。
 *
 * <p>沿用 Python 工程“state 存共享缓存、回调时原子取出并删除”的模型，Java 版统一使用 Redis，
 * 避免多实例部署时 /start 与 /callback 命中不同进程导致 state 丢失。key 规范为
 * {@code skillhub:auth:oauth:state:{provider}:{state}}，TTL 由 {@code skillhub.oauth.state-ttl} 控制，默认 10 分钟。
 */
@Component
public class OAuthStateStore {

    private static final Logger log = LoggerFactory.getLogger(OAuthStateStore.class);

    /** state 可接受的字符范围与长度，避免畸形值进入 Redis key */
    private static final Pattern STATE_PATTERN = Pattern.compile("^[A-Za-z0-9_-]{8,256}$");

    private final RedisClient redisClient;

    private final OAuthProperties oauthProperties;

    /**
     * 构造 state 存储。
     *
     * @param redisClient      Redis 客户端
     * @param oauthProperties  OAuth 配置
     */
    public OAuthStateStore(RedisClient redisClient, OAuthProperties oauthProperties) {
        this.redisClient = redisClient;
        this.oauthProperties = oauthProperties;
    }

    /**
     * 生成并保存一次性 state。
     *
     * @param provider   登录来源
     * @param redirectTo 已校验的回跳地址，可为空
     * @return 生成的 state
     */
    public String create(OAuthProvider provider, String redirectTo) {
        if (provider == null) {
            throw new IllegalArgumentException("OAuth provider 不能为空");
        }
        String state = SecureTokenGenerator.generate();
        OAuthStateRecord record = OAuthStateRecord.builder()
                .provider(provider.getCode())
                .redirectTo(redirectTo)
                .build();
        redisClient.setObject(stateKey(provider, state), record, oauthProperties.getStateTtl());
        return state;
    }

    /**
     * 读取 state 记录但不消费。
     *
     * <p>回调入口在配置校验、厂商取消授权等早期错误分支中需要回跳目标，此时先用 peek 取 redirect_to；
     * 真正继续登录前仍必须调用 {@link #consume} 原子消费 state，避免重放。
     *
     * @param provider 登录来源
     * @param state    回调携带的 state
     * @return state 记录；不存在、格式非法或厂商不匹配时返回 null
     */
    public OAuthStateRecord peek(OAuthProvider provider, String state) {
        if (provider == null || state == null || !STATE_PATTERN.matcher(state).matches()) {
            return null;
        }
        OAuthStateRecord record = redisClient.getObject(stateKey(provider, state), OAuthStateRecord.class);
        return validateRecord(provider, record);
    }

    /**
     * 校验并消费一次性 state：原子读取并删除，不存在、格式非法或厂商不匹配时返回 null。
     *
     * <p>供 OAuth 回调接口使用：只有一次性、未过期的 state 才能继续换取令牌；
     * 原子删除可避免并发回调重复使用同一个 state。
     *
     * @param provider 登录来源
     * @param state    回调携带的 state
     * @return state 记录；无效时返回 null
     */
    public OAuthStateRecord consume(OAuthProvider provider, String state) {
        if (provider == null || state == null || !STATE_PATTERN.matcher(state).matches()) {
            return null;
        }
        OAuthStateRecord record = redisClient.getAndDeleteObject(stateKey(provider, state), OAuthStateRecord.class);
        return validateRecord(provider, record);
    }

    /**
     * 校验 state 记录的厂商与生成接口一致。
     *
     * @param provider 登录来源
     * @param record   state 记录
     * @return 校验通过的记录；否则返回 null
     */
    private OAuthStateRecord validateRecord(OAuthProvider provider, OAuthStateRecord record) {
        if (record == null) {
            return null;
        }
        if (!provider.getCode().equals(record.getProvider())) {
            log.warn("OAuth state provider mismatch: expected={}, actual={}", provider.getCode(), record.getProvider());
            return null;
        }
        return record;
    }

    /**
     * 生成 state 的 Redis key。
     *
     * @param provider 登录来源
     * @param state    state 值
     * @return Redis key
     */
    private String stateKey(OAuthProvider provider, String state) {
        return RedisKeyConstants.AUTH_OAUTH_STATE_PREFIX + provider.getCode() + ":" + state;
    }
}
