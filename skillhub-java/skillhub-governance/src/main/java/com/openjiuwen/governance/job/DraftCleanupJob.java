package com.openjiuwen.governance.job;

import com.openjiuwen.common.constant.TimeConstants;
import com.openjiuwen.common.publication.DraftCleanupRequestedEvent;
import com.openjiuwen.common.redis.RedisClient;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.scheduling.annotation.EnableScheduling;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import java.time.LocalDateTime;
import java.util.UUID;

/** 治理模块只负责定时和集群互斥，通过同步Spring事件交给资产模块执行自己的数据库删除。 */
@Component
@EnableScheduling
@Slf4j
@RequiredArgsConstructor
@EnableConfigurationProperties(DraftCleanupProperties.class)
@ConditionalOnProperty(name = {"skillhub.storage.enabled", "skillhub.draft-cleanup.enabled"}, havingValue = "true")
public class DraftCleanupJob {
    private final RedisClient redis;
    private final ApplicationEventPublisher events;
    private final DraftCleanupProperties properties;

    /** 每日触发，锁被占用则跳过；不提供HTTP调试入口，不使用用户令牌或固定发布者。 */
    @Scheduled(cron = "${skillhub.draft-cleanup.cron:0 30 3 * * *}", zone = "Asia/Shanghai")
    public void clean() {
        String owner = UUID.randomUUID().toString();
        boolean acquired = false;
        try {
            acquired = redis.setIfAbsent(DraftCleanupRequestedEvent.LOCK_KEY, owner, DraftCleanupRequestedEvent.LEASE);
            if (!acquired) { log.info("草稿清理已有节点执行，本次跳过"); return; }
            // 整轮固定截止时间，处理耗时不会扩大本轮删除范围；监听器同步处理并按批续租。
            var cutoff = LocalDateTime.now(TimeConstants.ZONE).minusDays(30);
            events.publishEvent(new DraftCleanupRequestedEvent(cutoff, properties.getBatchSize(), owner));
        } catch (RuntimeException ex) {
            log.warn("草稿清理已中止，等待下次执行 exceptionType={}", ex.getClass().getSimpleName());
        } finally {
            if (acquired) {
                try { redis.deleteIfValue(DraftCleanupRequestedEvent.LOCK_KEY, owner); }
                catch (RuntimeException ex) { log.warn("草稿清理租约释放失败，等待自动过期 exceptionType={}", ex.getClass().getSimpleName()); }
            }
        }
    }
}
