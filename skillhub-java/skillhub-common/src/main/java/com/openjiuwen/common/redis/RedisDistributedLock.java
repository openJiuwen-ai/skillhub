package com.openjiuwen.common.redis;

import jakarta.annotation.PostConstruct;
import jakarta.annotation.PreDestroy;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.DefaultRedisScript;
import org.springframework.stereotype.Component;

import java.util.Collections;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;

/**
 * 基于 Redis 的分布式锁实现，带看门狗自动续期。
 *
 * <p>加锁使用 SET NX PX，释放使用 Lua 比较持有者后删除，续期使用 Lua 比较持有者后 PEXPIRE，
 * 避免误删或误续其他实例的锁。看门狗只续期本实例当前持有的锁，锁释放后立即停止续期。
 */
@Component
public class RedisDistributedLock implements DistributedLock {

    private static final Logger log = LoggerFactory.getLogger(RedisDistributedLock.class);

    /** 锁持有者标识前缀，使用 UUID + 线程 ID 保证实例内唯一 */
    private static final String OWNER_SEPARATOR = "-";

    /** 看门狗扫描周期（毫秒） */
    private static final long WATCHDOG_INTERVAL_MS = 1000L;

    /** 剩余 TTL 小于过期时间的 1/3 时续期 */
    private static final long RENEW_THRESHOLD_DIVISOR = 3L;

    /** Lua：仅当锁值匹配时删除 */
    private static final DefaultRedisScript<Long> UNLOCK_SCRIPT = new DefaultRedisScript<>(
            "if redis.call('get', KEYS[1]) == ARGV[1] then "
                    + "return redis.call('del', KEYS[1]) else return 0 end",
            Long.class);

    /** Lua：仅当锁值匹配时续期 */
    private static final DefaultRedisScript<Long> RENEW_SCRIPT = new DefaultRedisScript<>(
            "if redis.call('get', KEYS[1]) == ARGV[1] then "
                    + "return redis.call('pexpire', KEYS[1], ARGV[2]) else return 0 end",
            Long.class);

    private final StringRedisTemplate redisTemplate;

    /** 本实例持有的自动续期锁：key -> 锁信息 */
    private final Map<String, WatchDogLock> watchDogLocks = new ConcurrentHashMap<>();

    private ScheduledExecutorService watchdogExecutor;

    private ScheduledFuture<?> watchdogFuture;

    /**
     * 构造 Redis 分布式锁。
     *
     * @param redisTemplate Redis 字符串模板
     */
    public RedisDistributedLock(StringRedisTemplate redisTemplate) {
        this.redisTemplate = redisTemplate;
    }

    /**
     * 启动看门狗。
     */
    @PostConstruct
    public void init() {
        watchdogExecutor = Executors.newSingleThreadScheduledExecutor(runnable -> {
            Thread thread = new Thread(runnable, "skillhub-lock-watchdog");
            thread.setDaemon(true);
            return thread;
        });
        watchdogFuture = watchdogExecutor.scheduleWithFixedDelay(
                this::renewExpiringLocks, WATCHDOG_INTERVAL_MS, WATCHDOG_INTERVAL_MS, TimeUnit.MILLISECONDS);
    }

    /**
     * 停止看门狗并释放本实例续期任务。
     */
    @PreDestroy
    public void destroy() {
        if (watchdogFuture != null) {
            watchdogFuture.cancel(false);
        }
        if (watchdogExecutor != null) {
            watchdogExecutor.shutdownNow();
        }
    }

    /**
     * 尝试获取锁。
     */
    @Override
    public String tryLock(String key, long expireMs) {
        if (key == null || key.isBlank() || expireMs <= 0) {
            return null;
        }
        String owner = UUID.randomUUID() + OWNER_SEPARATOR + Thread.currentThread().getId();
        Boolean success = redisTemplate.opsForValue()
                .setIfAbsent(key, owner, expireMs, TimeUnit.MILLISECONDS);
        return Boolean.TRUE.equals(success) ? owner : null;
    }

    /**
     * 释放锁。
     */
    @Override
    public boolean unlock(String key, String value) {
        if (key == null || key.isBlank() || value == null || value.isBlank()) {
            return false;
        }
        Long result = redisTemplate.execute(UNLOCK_SCRIPT, Collections.singletonList(key), value);
        boolean released = result != null && result > 0;
        if (!released) {
            log.warn("分布式锁释放失败，锁可能已过期或已不属于当前实例 key={}", key);
        }
        return released;
    }

    /**
     * 尝试获取带自动续期的锁。
     */
    @Override
    public String tryLockAutoRenewal(String key, long expireMs) {
        if (key == null || key.isBlank() || expireMs < 3000L) {
            return null;
        }
        String value = tryLock(key, expireMs);
        if (value == null) {
            return null;
        }
        watchDogLocks.put(key, new WatchDogLock(value, expireMs));
        return value;
    }

    /**
     * 释放带自动续期的锁。
     */
    @Override
    public boolean unlockAutoRenewal(String key, String value) {
        if (key == null || key.isBlank() || value == null || value.isBlank()) {
            return false;
        }
        watchDogLocks.remove(key);
        return unlock(key, value);
    }

    /**
     * 看门狗：为本实例持有且剩余 TTL 小于 1/3 的锁续期。
     */
    private void renewExpiringLocks() {
        for (Map.Entry<String, WatchDogLock> entry : watchDogLocks.entrySet()) {
            String key = entry.getKey();
            WatchDogLock lock = entry.getValue();
            try {
                Long ttl = redisTemplate.getExpire(key, TimeUnit.MILLISECONDS);
                if (ttl == null || ttl <= 0) {
                    watchDogLocks.remove(key, lock);
                    continue;
                }
                if (ttl <= lock.expireMs / RENEW_THRESHOLD_DIVISOR) {
                    Long renewed = redisTemplate.execute(RENEW_SCRIPT,
                            Collections.singletonList(key), lock.value, String.valueOf(lock.expireMs));
                    if (renewed == null || renewed <= 0) {
                        watchDogLocks.remove(key, lock);
                        log.warn("分布式锁续期失败，锁可能已失效 key={}", key);
                    }
                }
            } catch (Exception ex) {
                log.warn("分布式锁续期异常 key={}", key, ex);
            }
        }
    }

    /**
     * 自动续期锁信息。
     *
     * @param value    锁持有者标识
     * @param expireMs 锁过期时间（毫秒）
     */
    private record WatchDogLock(String value, long expireMs) {
    }
}
