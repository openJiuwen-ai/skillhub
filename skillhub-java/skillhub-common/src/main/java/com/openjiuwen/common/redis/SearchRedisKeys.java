package com.openjiuwen.common.redis;

/** 检索派生索引的共享键，值均不包含用户身份和存储凭据。 */
public final class SearchRedisKeys {
    public static final String CURRENT = RedisKeyConstants.SEARCH_INDEX_CURRENT;
    public static final String RELOAD_TOPIC = RedisKeyConstants.SEARCH_INDEX_RELOAD_TOPIC;
    public static final String PENDING = RedisKeyConstants.SEARCH_INDEX_PENDING;
    /** 工具类禁止实例化。 */
    private SearchRedisKeys() { }
}
