package com.openjiuwen.common.redis;

/**
 * 公共分布式锁契约。
 *
 * <p>基于 Redis 实现，供定时任务、异步扫描等集群部署场景防止多实例重复执行。
 * 锁 key 必须取 {@link RedisKeyConstants} 中定义的完整前缀常量，禁止业务代码手拼完整 key。
 */
public interface DistributedLock {

    /**
     * 尝试获取锁。
     *
     * @param key     锁 key
     * @param expireMs 锁过期时间（毫秒）
     * @return 锁持有标识，获取失败返回 null
     */
    String tryLock(String key, long expireMs);

    /**
     * 释放锁，仅释放当前持有者自己的锁。
     *
     * @param key   锁 key
     * @param value 锁持有标识
     * @return 是否释放成功
     */
    boolean unlock(String key, String value);

    /**
     * 尝试获取带自动续期的锁。
     *
     * @param key      锁 key
     * @param expireMs 锁过期时间（毫秒）
     * @return 锁持有标识，获取失败返回 null
     */
    String tryLockAutoRenewal(String key, long expireMs);

    /**
     * 释放带自动续期的锁。
     *
     * @param key   锁 key
     * @param value 锁持有标识
     * @return 是否释放成功
     */
    boolean unlockAutoRenewal(String key, String value);
}
