package com.openjiuwen.distribution.download;

import com.openjiuwen.common.error.BizException;
import com.openjiuwen.common.redis.RedisClient;
import com.openjiuwen.common.security.ArtifactPrincipal;
import com.openjiuwen.common.storage.StorageProperties;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.BDDMockito.*;

/** 下载限流阈值测试。 */
class ArtifactRateLimiterTest {
    @Test
    @DisplayName("主体超过每分钟额度返回429")
    void rejectsExceededWindow() {
        var redis = mock(RedisClient.class);
        given(redis.incrementWindow(any(), any())).willReturn(61L);
        var limiter = new ArtifactRateLimiter(redis, new StorageProperties());
        assertThatThrownBy(() -> limiter.check(ArtifactPrincipal.anonymous(), "127.0.0.1"))
                .isInstanceOfSatisfying(BizException.class, ex -> assertThat(ex.getCode()).isEqualTo(10007));
    }
}
