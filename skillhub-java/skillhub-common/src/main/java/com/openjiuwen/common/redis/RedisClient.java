package com.openjiuwen.common.redis;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.DefaultRedisScript;
import org.springframework.stereotype.Component;

import java.time.Duration;
import java.util.Collections;
import java.util.Objects;

/**
 * Redis 公共操作封装。
 *
 * <p>基于 Spring Boot 自动配置的 {@link StringRedisTemplate}（Lettuce 连接池，连接参数见
 * application-{profile}.yml 中的 spring.data.redis）。所有写操作都要求显式传入正的 TTL，
 * 从工具层强制落实 key 过期规范。
 *
 * <p>序列化约定：
 * <ul>
 *     <li>简单值使用字符串（{@link StringRedisTemplate}）</li>
 *     <li>对象缓存统一走 {@link #setObject} / {@link #getObject}，使用与接口一致的 Jackson 规则
 *         序列化为 JSON 字符串，禁止使用 Java 原生序列化</li>
 *     <li>一次性 key 的读取并消费使用 Lua 脚本保证原子性</li>
 * </ul>
 */
@Component
public class RedisClient {

    /**
     * 原子读取并删除：存在则返回原值并删除，不存在返回 nil。
     * 使用 Lua 脚本兼容 Redis 6.2 以下版本（等价于 GETDEL）。
     */
    private static final DefaultRedisScript<String> GET_AND_DELETE_SCRIPT = new DefaultRedisScript<>(
            "local value = redis.call('GET', KEYS[1]) "
                    + "if value then redis.call('DEL', KEYS[1]) end "
                    + "return value",
            String.class);



    private final StringRedisTemplate redisTemplate;

    private final ObjectMapper objectMapper;

    /**
     * 构造 Redis 客户端。
     *
     * @param redisTemplate Redis 字符串模板
     * @param objectMapper  JSON 序列化器
     */
    public RedisClient(StringRedisTemplate redisTemplate, ObjectMapper objectMapper) {
        this.redisTemplate = Objects.requireNonNull(redisTemplate, "redisTemplate 不能为空");
        this.objectMapper = Objects.requireNonNull(objectMapper, "objectMapper 不能为空");
    }

    /**
     * 读取字符串值。
     */
    public String get(String key) {
        validateKey(key);
        return redisTemplate.opsForValue().get(key);
    }

    /**
     * 写入字符串值并设置过期时间。
     */
    public void set(String key, String value, Duration ttl) {
        validateKey(key);
        validateTtl(ttl);
        if (value == null) {
            throw new IllegalArgumentException("Redis value 不能为空");
        }
        redisTemplate.opsForValue().set(key, value, ttl);
    }

    /**
     * 写入对象（JSON 序列化）并设置过期时间。
     */
    public void setObject(String key, Object value, Duration ttl) {
        validateKey(key);
        validateTtl(ttl);
        if (value == null) {
            throw new IllegalArgumentException("Redis value 不能为空");
        }
        try {
            set(key, objectMapper.writeValueAsString(value), ttl);
        } catch (JsonProcessingException ex) {
            throw new IllegalStateException("Redis JSON 序列化失败", ex);
        }
    }

    /**
     * 读取对象（JSON 反序列化），key 不存在返回 null。
     */
    public <T> T getObject(String key, Class<T> type) {
        return fromJson(get(key), type);
    }

    /**
     * 仅当 key 不存在时写入，用于幂等控制与简单互斥，成功返回 true。
     */
    public boolean setIfAbsent(String key, String value, Duration ttl) {
        validateKey(key);
        validateTtl(ttl);
        if (value == null) {
            throw new IllegalArgumentException("Redis value 不能为空");
        }
        return Boolean.TRUE.equals(redisTemplate.opsForValue().setIfAbsent(key, value, ttl));
    }

    /**
     * 删除 key，返回是否删除成功。
     */
    public boolean delete(String key) {
        validateKey(key);
        return redisTemplate.delete(key);
    }

    /** 原子保留较晚的时间戳并续期，用于对象删除保护期，避免旧任务缩短新保护期。 */
    public long extendDeadline(String key, long deadline, Duration ttl) {
        validateKey(key); validateTtl(ttl);
        if (deadline < 0) throw new IllegalArgumentException("保护截止时间不合法");
        Long result = redisTemplate.execute(new DefaultRedisScript<>(
                "local old=tonumber(redis.call('GET',KEYS[1]) or '0'); local next=math.max(old,tonumber(ARGV[1])); "
                        + "redis.call('SET',KEYS[1],tostring(next),'PX',ARGV[2]); return next", Long.class),
                Collections.singletonList(key), Long.toString(deadline), Long.toString(ttl.toMillis()));
        return Objects.requireNonNull(result, "保护期持久化未确认");
    }

    /** 只释放本次持有的租约，不能删除租约过期后其他节点取得的新锁。 */
    public void deleteIfValue(String key, String value) {
        validateKey(key); Objects.requireNonNull(value);
        redisTemplate.execute(new DefaultRedisScript<>(
                "if redis.call('GET',KEYS[1])==ARGV[1] then return redis.call('DEL',KEYS[1]) else return 0 end", Long.class),
                Collections.singletonList(key), value);
    }

    /** 原子核对拥有者并续期；锁已过期或被其他节点取得时返回false，不能重新创建锁。 */
    public boolean renewIfValue(String key, String value, Duration ttl) {
        validateKey(key); validateTtl(ttl); Objects.requireNonNull(value, "value");
        Long renewed = redisTemplate.execute(new DefaultRedisScript<>(
                "if redis.call('GET',KEYS[1])==ARGV[1] then return redis.call('PEXPIRE',KEYS[1],ARGV[2]) else return 0 end", Long.class),
                Collections.singletonList(key), value, Long.toString(ttl.toMillis()));
        return Long.valueOf(1L).equals(renewed);
    }

    /**
     * 判断 key 是否存在。
     */
    public boolean hasKey(String key) {
        validateKey(key);
        return redisTemplate.hasKey(key);
    }

    /** 有界索引补偿队列等延迟任务使用有序集合，写入和TTL在同一脚本中完成。 */
    public void schedule(String key, String member, long dueAt, Duration ttl) {
        validateKey(key); validateTtl(ttl); Objects.requireNonNull(member);
        if (member.isBlank() || dueAt < 0) throw new IllegalArgumentException("延迟任务成员或时间不合法");
        Long written = redisTemplate.execute(new DefaultRedisScript<>("redis.call('ZADD',KEYS[1],ARGV[1],ARGV[2]); "
                + "redis.call('PEXPIRE',KEYS[1],ARGV[3]); return 1", Long.class),
                Collections.singletonList(key), Long.toString(dueAt), member, Long.toString(ttl.toMillis()));
        if (!Long.valueOf(1L).equals(written)) throw new IllegalStateException("延迟任务持久化未确认");
    }

    /** 读取已经到期的有限任务；消费方应有分布式互斥，成功后再按唯一member确认。 */
    public java.util.Set<String> due(String key, long now, int limit) {
        validateKey(key);
        if (limit < 1 || limit > 100) throw new IllegalArgumentException("延迟任务批量不合法");
        var values = redisTemplate.opsForZSet().rangeByScore(key, 0, now, 0, limit);
        return values == null ? java.util.Set.of() : values;
    }

    /** 只确认本次任务的唯一标识，后续同资产的新事件不会被误删除。 */
    public void acknowledge(String key, String member) { validateKey(key); redisTemplate.opsForZSet().remove(key, member); }

    /** 发布仅含对象快照标识的热加载通知，消息不得包含凭据或包内容。 */
    public void publish(String channel, String message) { validateKey(channel); redisTemplate.convertAndSend(channel, message); }

    /**
     * 原子计数并在首次请求时设置窗口 TTL，避免 INCR 与 EXPIRE 分离造成永久计数。
     * @param key 使用RedisKeyConstants完整前缀构造的计数键
     * @param ttl 固定窗口长度
     * @return 当前窗口计数
     */
    public long incrementWindow(String key, Duration ttl) {
        validateKey(key);
        validateTtl(ttl);
        var script = new DefaultRedisScript<Long>("local n = redis.call('INCR', KEYS[1]) "
                + "if n == 1 then redis.call('PEXPIRE', KEYS[1], ARGV[1]) end return n", Long.class);
        Long count = redisTemplate.execute(script, Collections.singletonList(key), Long.toString(ttl.toMillis()));
        if (count == null) {
            throw new IllegalStateException("Redis 限流计数失败");
        }
        return count;
    }

    /**
     * 设置过期时间，返回是否设置成功。
     */
    public boolean expire(String key, Duration ttl) {
        validateKey(key);
        validateTtl(ttl);
        return Boolean.TRUE.equals(redisTemplate.expire(key, ttl));
    }

    /**
     * 原子读取并删除 key（一次性令牌、验证码、幂等键等），不存在返回 null。
     */
    public String getAndDelete(String key) {
        validateKey(key);
        return redisTemplate.execute(GET_AND_DELETE_SCRIPT, Collections.singletonList(key));
    }

    /**
     * 原子读取并删除对象（JSON 反序列化），不存在返回 null。
     */
    public <T> T getAndDeleteObject(String key, Class<T> type) {
        return fromJson(getAndDelete(key), type);
    }



    /**
     * JSON 反序列化，JSON 为空时返回 null。
     *
     * @param json JSON 字符串
     * @param type 目标类型
     * @param <T>  目标类型
     * @return 反序列化结果
     */
    private <T> T fromJson(String json, Class<T> type) {
        if (json == null) {
            return null;
        }
        if (type == null) {
            throw new IllegalArgumentException("Redis 目标类型不能为空");
        }
        try {
            return objectMapper.readValue(json, type);
        } catch (JsonProcessingException ex) {
            throw new IllegalStateException("Redis JSON 反序列化失败", ex);
        }
    }

    /**
     * 校验 key 非空。
     *
     * @param key Redis key
     */
    private void validateKey(String key) {
        if (key == null || key.isBlank()) {
            throw new IllegalArgumentException("Redis key 不能为空");
        }
    }

    /**
     * 校验 TTL 为正数。
     *
     * @param ttl 过期时间
     */
    private void validateTtl(Duration ttl) {
        if (ttl == null || ttl.isZero() || ttl.isNegative()) {
            throw new IllegalArgumentException("Redis TTL 必须为正数");
        }
    }
}
