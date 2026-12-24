package com.openjiuwen.marketplace.storage;

import com.openjiuwen.common.storage.S3Config;
import com.openjiuwen.common.storage.S3StorageServiceImpl;
import com.openjiuwen.common.storage.StorageDeletionQueue;
import com.openjiuwen.common.redis.RedisClient;
import com.fasterxml.jackson.databind.ObjectMapper;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import software.amazon.awssdk.services.s3.S3Client;
import com.openjiuwen.common.data.service.MarketAssetVersionsService;
import static org.mockito.Mockito.mock;

import static org.assertj.core.api.Assertions.*;

/** 存储配置开关、依赖注入及非法 TTL 的启动验证。 */
class StorageConfigurationTest {
    private final ApplicationContextRunner runner = new ApplicationContextRunner()
            .withUserConfiguration(S3Config.class, S3StorageServiceImpl.class, ArtifactStorageService.class, StorageDeletionQueue.class)
            .withBean(MarketAssetVersionsService.class, () -> mock(MarketAssetVersionsService.class))
            .withBean(RedisClient.class, () -> mock(RedisClient.class))
            .withBean(ObjectMapper.class, ObjectMapper::new);

    @Test
    @DisplayName("未启用时不创建对象存储客户端")
    void disabledDoesNotRequireCredentials() {
        runner.run(context -> assertThat(context).doesNotHaveBean(S3Client.class));
    }

    @Test
    @DisplayName("启用且配置完整时可装配存储服务")
    void enabledWiresAllStorageBeans() {
        runner.withPropertyValues("skillhub.storage.enabled=true", "skillhub.storage.bucket=skillhub",
                "skillhub.storage.access-key=test", "skillhub.storage.secret-key=test-secret",
                "skillhub.storage.endpoint=http://localhost:9000").run(context -> {
                    assertThat(context).hasNotFailed();
                    assertThat(context).hasSingleBean(ArtifactStorageService.class);
                });
    }

    @Test
    @DisplayName("超过五分钟的签名有效期阻止启用")
    void rejectsExcessiveTtl() {
        runner.withPropertyValues("skillhub.storage.enabled=true", "skillhub.storage.bucket=skillhub",
                "skillhub.storage.presign-ttl=301s").run(context -> assertThat(context).hasFailed());
    }
}
