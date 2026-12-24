package com.openjiuwen.governance.job;

import com.openjiuwen.common.redis.RedisClient;
import org.junit.jupiter.api.Test;
import org.springframework.boot.env.YamlPropertySourceLoader;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.core.io.FileSystemResource;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Objects;

import static org.assertj.core.api.Assertions.*;
import static org.mockito.BDDMockito.mock;

/** 验证四环境配置的默认开启、环境变量显式关闭及批量边界，不加载数据库或对象存储自动配置。 */
class DraftCleanupConfigurationTest {
    private final ApplicationContextRunner runner = new ApplicationContextRunner().withUserConfiguration(DraftCleanupJob.class)
            .withBean(RedisClient.class, () -> mock(RedisClient.class));

    /** 开关未启用或对象存储关闭均不能注册调度任务。 */
    @Test void disabledTaskOrStorageDoesNotRegisterJob() {
        runner.withPropertyValues("skillhub.storage.enabled=true", "skillhub.draft-cleanup.enabled=false")
                .run(context -> assertThat(context).doesNotHaveBean(DraftCleanupJob.class));
        runner.withPropertyValues("skillhub.storage.enabled=false", "skillhub.draft-cleanup.enabled=true")
                .run(context -> assertThat(context).doesNotHaveBean(DraftCleanupJob.class));
    }

    /** 批量必须在1至100之间，开启任务时错误配置应在启动阶段明确失败。 */
    @Test void enabledTaskRejectsInvalidBatchLimits() {
        for (String size : List.of("0", "101")) {
            runner.withPropertyValues("skillhub.storage.enabled=true", "skillhub.draft-cleanup.enabled=true", "skillhub.draft-cleanup.batch-size=" + size)
                    .run(context -> assertThat(context).hasFailed());
        }
    }

    /** 加载真实四份YAML只绑定本任务配置，确认默认值及环境变量覆盖，无需手工维护测试副本。 */
    @Test void allYamlProfilesRetainDefaultsAndEnvironmentOverrides() throws Exception {
        Path root = Path.of("").toAbsolutePath();
        while (root != null && !Files.isDirectory(root.resolve("skillhub-starter/src/main/resources"))) root = root.getParent();
        Path resources = Objects.requireNonNull(root).resolve("skillhub-starter/src/main/resources");
        for (String name : List.of("application.yml", "application-dev.yml", "application-sit.yml", "application-uat.yml")) {
            var sources = new YamlPropertySourceLoader().load(name, new FileSystemResource(resources.resolve(name)));
            assertThat(sources.get(0).getProperty("skillhub.draft-cleanup.enabled"))
                    .isEqualTo("${SKILLHUB_DRAFT_CLEANUP_ENABLED:true}");
            var yamlRunner = runner.withInitializer(context -> sources.forEach(source -> context.getEnvironment().getPropertySources().addLast(source)));
            yamlRunner.withPropertyValues("SKILLHUB_DRAFT_CLEANUP_ENABLED=false", "skillhub.storage.enabled=true",
                            "SKILLHUB_DRAFT_CLEANUP_CRON=0 30 3 * * *", "SKILLHUB_DRAFT_CLEANUP_BATCH_SIZE=100")
                    .run(context -> {
                        assertThat(context).doesNotHaveBean(DraftCleanupJob.class);
                        assertThat(context.getEnvironment().getProperty("skillhub.draft-cleanup.cron")).isEqualTo("0 30 3 * * *");
                        assertThat(context.getEnvironment().getProperty("skillhub.draft-cleanup.batch-size")).isEqualTo("100");
                    });
            yamlRunner.withPropertyValues("skillhub.storage.enabled=true", "SKILLHUB_DRAFT_CLEANUP_ENABLED=true",
                            "SKILLHUB_DRAFT_CLEANUP_CRON=0 15 4 * * *", "SKILLHUB_DRAFT_CLEANUP_BATCH_SIZE=20")
                    .run(context -> {
                        assertThat(context).hasSingleBean(DraftCleanupJob.class);
                        var properties = context.getBean(DraftCleanupProperties.class);
                        assertThat(properties.isEnabled()).isTrue(); assertThat(properties.getBatchSize()).isEqualTo(20);
                        assertThat(properties.getCron()).isEqualTo("0 15 4 * * *");
                    });
        }
    }
}
