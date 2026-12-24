package com.openjiuwen.common.redis;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.RedisScript;

import java.time.Duration;
import java.util.List;

import static org.assertj.core.api.Assertions.*;
import static org.mockito.BDDMockito.*;

/** 条件续租公共客户端的确认结果及参数边界，不连接开发Redis。 */
class RedisLeaseRenewalTest {
    private final StringRedisTemplate template = mock(StringRedisTemplate.class);
    private final RedisClient client = new RedisClient(template, new ObjectMapper());

    /** 只有脚本明确返回1才确认租约，锁不存在、拥有者变化或无确认结果均不能继续执行任务。 */
    @Test void renewRequiresPositiveOwnerConfirmation() {
        given(template.execute(any(RedisScript.class), anyList(), any(), any())).willReturn(1L, 0L, null);
        String key = RedisKeyConstants.LOCK_DRAFT_CLEANUP;
        assertThat(client.renewIfValue(key, "owner", Duration.ofMinutes(5))).isTrue();
        assertThat(client.renewIfValue(key, "other", Duration.ofMinutes(5))).isFalse();
        assertThat(client.renewIfValue(key, "owner", Duration.ofMinutes(5))).isFalse();
        then(template).should(times(2)).execute(any(RedisScript.class), eq(List.of(key)), eq("owner"), eq("300000"));
    }

    /** 非法TTL或缺失拥有者在发送脚本前拒绝，禁止创建不失效的后台任务锁。 */
    @Test void renewalRequiresOwnerAndPositiveTtl() {
        assertThatThrownBy(() -> client.renewIfValue(RedisKeyConstants.LOCK_DRAFT_CLEANUP, "owner", Duration.ZERO)).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> client.renewIfValue(RedisKeyConstants.LOCK_DRAFT_CLEANUP, null, Duration.ofMinutes(5))).isInstanceOf(NullPointerException.class);
        then(template).shouldHaveNoInteractions();
    }
}
