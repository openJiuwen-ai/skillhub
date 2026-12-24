package com.openjiuwen.common.redis;

import java.time.Duration;

/**
 * Redis 常用过期时间常量。
 *
 * <p>除持久化配置类数据外，所有业务 key 必须设置 TTL；具体业务 key 的 TTL 由模块在
 * key 常量处显式声明并注释，禁止无限期缓存会话、令牌、限流计数与锁。
 */
public final class RedisTtl {

    public static final Duration ONE_MINUTE = Duration.ofMinutes(1);
    public static final Duration FIVE_MINUTES = Duration.ofMinutes(5);
    public static final Duration TEN_MINUTES = Duration.ofMinutes(10);
    public static final Duration THIRTY_MINUTES = Duration.ofMinutes(30);
    public static final Duration ONE_HOUR = Duration.ofHours(1);
    public static final Duration ONE_DAY = Duration.ofDays(1);
    public static final Duration SEVEN_DAYS = Duration.ofDays(7);
    public static final Duration THIRTY_DAYS = Duration.ofDays(30);

    /** 工具类禁止实例化。 */
    private RedisTtl() {
    }
}
