package com.openjiuwen.distribution.download;

import com.openjiuwen.common.error.BizException;
import com.openjiuwen.common.error.CommonErrorCode;
import com.openjiuwen.common.redis.ArtifactRedisKeys;
import com.openjiuwen.common.redis.RedisClient;
import com.openjiuwen.common.security.ArtifactPrincipal;
import com.openjiuwen.common.storage.StorageProperties;
import lombok.RequiredArgsConstructor;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.dao.DataAccessException;
import org.springframework.stereotype.Service;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Duration;
import java.util.HexFormat;

/** Redis 原子固定窗口限流，登录用户按用户、密钥按群组、匿名按实际连接 IP 计数。 */
@Service
@RequiredArgsConstructor
@ConditionalOnProperty(name = "skillhub.storage.enabled", havingValue = "true")
public class ArtifactRateLimiter {
    private final RedisClient redis;
    private final StorageProperties properties;

    /** 检查请求额度；Redis 故障返回 503，超限返回 429。 */
    public void check(ArtifactPrincipal principal, String ip) {
        String subject = principal.groupId() != null ? "group/" + principal.groupId()
                : principal.userId() != null ? "user/" + principal.userId() : "ip/" + ip;
        try {
            String hash = HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256")
                    .digest(subject.getBytes(StandardCharsets.UTF_8)));
            if (redis.incrementWindow(ArtifactRedisKeys.requestRate(hash), Duration.ofMinutes(1)) > properties.getRequestsPerMinute()) {
                throw new BizException(CommonErrorCode.TOO_MANY_REQUESTS);
            }
        } catch (DataAccessException | NoSuchAlgorithmException | IllegalStateException ex) {
            throw new BizException(CommonErrorCode.SERVICE_UNAVAILABLE, "下载限流服务暂不可用");
        }
    }
}
