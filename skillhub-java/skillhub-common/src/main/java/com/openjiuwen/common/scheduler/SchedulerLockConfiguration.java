package com.openjiuwen.common.scheduler;

import net.javacrumbs.shedlock.core.LockProvider;
import net.javacrumbs.shedlock.provider.redis.spring.RedisLockProvider;
import net.javacrumbs.shedlock.spring.annotation.EnableSchedulerLock;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.data.redis.connection.RedisConnectionFactory;

/**
 * 定时任务分布式锁配置。
 *
 * <p>使用 ShedLock 的 Redis LockProvider，锁键以 {@code skillhub} 作为环境前缀；
 * 业务模块可通过 {@code @SchedulerLock} 或 {@link SchedulerTaskExecutor} 的编程式锁复用。
 */
@Configuration
@EnableSchedulerLock(defaultLockAtMostFor = "10m")
public class SchedulerLockConfiguration {

    /**
     * 创建基于 Redis 的 ShedLock 锁提供者。
     *
     * @param connectionFactory Redis 连接工厂
     * @return ShedLock 锁提供者
     */
    @Bean
    public LockProvider lockProvider(RedisConnectionFactory connectionFactory) {
        return new RedisLockProvider(connectionFactory, "skillhub");
    }
}
