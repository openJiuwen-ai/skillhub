package com.openjiuwen.governance.service;

import com.baomidou.mybatisplus.core.conditions.query.QueryWrapper;
import com.openjiuwen.common.constant.TimeConstants;
import com.openjiuwen.common.scheduler.SchedulerTaskDefinition;
import com.openjiuwen.common.scheduler.SchedulerTaskExecutor;
import com.openjiuwen.governance.entity.SiteNotifications;
import jakarta.annotation.PostConstruct;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;

import java.time.Duration;
import java.time.LocalDateTime;

/**
 * 站内通知清理任务。
 *
 * <p>每日删除创建时间早于 90 天前的站内通知，通过 common {@code SchedulerTaskExecutor} 获取
 * ShedLock 分布式锁并记录最近一次执行状态。
 */
@Service
public class NotificationCleanupService {

    private static final Logger log = LoggerFactory.getLogger(NotificationCleanupService.class);

    /** 通知保留天数 */
    private static final int RETENTION_DAYS = 90;

    /** 任务 ID */
    public static final String TASK_ID = "notification-cleanup";

    /** 每日清理 cron */
    public static final String TASK_CRON = "0 0 4 * * *";

    /** 任务定义 */
    public static final SchedulerTaskDefinition TASK_DEFINITION = SchedulerTaskDefinition.builder()
            .taskId(TASK_ID)
            .name("通知清理")
            .cron(TASK_CRON)
            .lockAtMostFor(Duration.ofMinutes(10))
            .description("删除 90 天前的站内通知")
            .build();

    private final SiteNotificationsService siteNotificationsService;

    private final SchedulerTaskExecutor schedulerTaskExecutor;

    /**
     * 构造通知清理任务。
     *
     * @param siteNotificationsService 站内通知表级服务
     * @param schedulerTaskExecutor    定时任务执行器
     */
    public NotificationCleanupService(SiteNotificationsService siteNotificationsService,
                                      SchedulerTaskExecutor schedulerTaskExecutor) {
        this.siteNotificationsService = siteNotificationsService;
        this.schedulerTaskExecutor = schedulerTaskExecutor;
    }

    /**
     * 应用启动时登记任务定义。
     */
    @PostConstruct
    public void registerScheduledTask() {
        schedulerTaskExecutor.register(TASK_DEFINITION);
    }

    /**
     * 每日触发通知清理。
     */
    @Scheduled(cron = TASK_CRON, zone = TimeConstants.ZONE_ID)
    public void scheduledCleanup() {
        schedulerTaskExecutor.execute(TASK_DEFINITION, this::cleanupExpiredNotifications);
    }

    /**
     * 删除创建时间早于 90 天前的通知。
     */
    public void cleanupExpiredNotifications() {
        LocalDateTime cutoff = LocalDateTime.now(TimeConstants.ZONE).minusDays(RETENTION_DAYS);
        long candidates = siteNotificationsService.count(new QueryWrapper<SiteNotifications>()
                .lt("create_time", cutoff));
        if (candidates <= 0) {
            log.debug("站内通知清理：无超过 {} 天的通知", RETENTION_DAYS);
            return;
        }
        boolean removed = siteNotificationsService.remove(new QueryWrapper<SiteNotifications>()
                .lt("create_time", cutoff));
        if (removed) {
            log.info("站内通知清理完成：候选 {} 条，已删除", candidates);
        } else {
            log.warn("站内通知清理未删除记录：候选 {} 条", candidates);
        }
    }
}
