package com.openjiuwen.common.redis;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.ValueOperations;
import org.springframework.data.redis.core.script.RedisScript;

import java.lang.reflect.Proxy;
import java.time.Duration;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * Redis key 规范与 RedisClient 测试（使用内存替身，不依赖真实 Redis）。
 */
class RedisClientTest {

    private final InMemoryRedisTemplate redisTemplate = new InMemoryRedisTemplate();
    private final RedisClient redisClient = new RedisClient(redisTemplate, new ObjectMapper());

    @Test
    void shouldUseFullRedisKeyPrefixes() {
        assertThat(RedisKeyConstants.LOCK_REVIEW_SCAN_RECOVERY)
                .isEqualTo("skillhub:lock:review-scan-recovery");
        assertThat(RedisKeyConstants.LOCK_REVIEW_SCAN_PREFIX + "rr_1001")
                .isEqualTo("skillhub:lock:review-scan-rr_1001");
    }

    @Test
    void shouldSetWithTtl() {
        Duration ttl = Duration.ofMinutes(5);

        redisClient.set("skillhub:test:key", "value", ttl);

        assertThat(redisTemplate.values).containsEntry("skillhub:test:key", "value");
        assertThat(redisTemplate.ttls).containsEntry("skillhub:test:key", ttl);
    }

    @Test
    void shouldSerializeAndDeserializeObjectAsJson() throws Exception {
        Duration ttl = Duration.ofMinutes(5);
        Map<String, Object> value = Map.of("name", "skillhub", "count", 1);

        redisClient.setObject("skillhub:test:object", value, ttl);

        assertThat(redisTemplate.values.get("skillhub:test:object"))
                .contains("\"name\":\"skillhub\"")
                .contains("\"count\":1");
        assertThat(redisClient.getObject("skillhub:test:object", Map.class)).isEqualTo(value);
    }

    @Test
    void shouldSetIfAbsentWithTtl() {
        Duration ttl = Duration.ofSeconds(30);

        boolean acquired = redisClient.setIfAbsent("skillhub:lock:job", "1", ttl);

        assertThat(acquired).isTrue();
        assertThat(redisTemplate.values).containsEntry("skillhub:lock:job", "1");
        assertThat(redisTemplate.ttls).containsEntry("skillhub:lock:job", ttl);
    }

    @Test
    void shouldConsumeKeyAtomicallyWithLuaScript() {
        redisTemplate.scriptReturn = "user-1";

        String value = redisClient.getAndDelete("skillhub:auth:token:abc");

        assertThat(value).isEqualTo("user-1");
        assertThat(redisTemplate.executedScriptKeys).containsExactly(List.of("skillhub:auth:token:abc"));
    }

    @Test
    void shouldConsumeObjectAtomicallyWithLuaScript() {
        redisTemplate.scriptReturn = "{\"name\":\"skillhub\"}";

        Map<?, ?> value = redisClient.getAndDeleteObject("skillhub:test:object", Map.class);

        assertThat(value.get("name")).isEqualTo("skillhub");
    }

    @Test
    void shouldRejectMissingKeyOrNonPositiveTtl() {
        assertThatThrownBy(() -> redisClient.set("skillhub:test:key", "v", Duration.ZERO))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> redisClient.set("skillhub:test:key", "v", null))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> redisClient.get(" "))
                .isInstanceOf(IllegalArgumentException.class);
    }

    /**
     * 内存 Redis 替身：仅实现 RedisClient 用到的方法。
     */
    static class InMemoryRedisTemplate extends StringRedisTemplate {
        final Map<String, String> values = new HashMap<>();
        final Map<String, Duration> ttls = new HashMap<>();
        final List<List<String>> executedScriptKeys = new ArrayList<>();
        String scriptReturn;

        @Override
        @SuppressWarnings("unchecked")
        public ValueOperations<String, String> opsForValue() {
            return (ValueOperations<String, String>) Proxy.newProxyInstance(
                    ValueOperations.class.getClassLoader(),
                    new Class<?>[]{ValueOperations.class},
                    (proxy, method, args) -> {
                        String name = method.getName();
                        if ("set".equals(name) && args.length == 3) {
                            values.put((String) args[0], (String) args[1]);
                            ttls.put((String) args[0], (Duration) args[2]);
                            return null;
                        }
                        if ("setIfAbsent".equals(name) && args.length == 3) {
                            String key = (String) args[0];
                            if (values.containsKey(key)) {
                                return false;
                            }
                            values.put(key, (String) args[1]);
                            ttls.put(key, (Duration) args[2]);
                            return true;
                        }
                        if ("get".equals(name) && args.length == 1) {
                            return values.get(args[0]);
                        }
                        return null;
                    });
        }

        @Override
        public Boolean delete(String key) {
            return values.remove(key) != null;
        }

        @Override
        public Boolean hasKey(String key) {
            return values.containsKey(key);
        }

        @Override
        public Boolean expire(String key, Duration timeout) {
            ttls.put(key, timeout);
            return true;
        }

        @Override
        @SuppressWarnings("unchecked")
        public <T> T execute(RedisScript<T> script, List<String> keys, Object... args) {
            executedScriptKeys.add(keys);
            return (T) scriptReturn;
        }
    }
}
