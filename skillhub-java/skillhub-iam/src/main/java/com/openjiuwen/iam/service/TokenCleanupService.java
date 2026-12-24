package com.openjiuwen.iam.service;

import com.baomidou.mybatisplus.core.conditions.query.QueryWrapper;
import com.openjiuwen.iam.cache.AuthTokenCacheService;
import com.openjiuwen.iam.entity.UserTokens;
import com.openjiuwen.common.constant.TimeConstants;
import com.openjiuwen.common.scheduler.SchedulerTaskDefinition;
import com.openjiuwen.common.scheduler.SchedulerTaskExecutor;
import jakarta.annotation.PostConstruct;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.util.StringUtils;

import java.time.Duration;
import java.time.LocalDateTime;
import java.util.List;

/**
 * 登录令牌清理任务。
 *
 * <p>每小时删除 {@code last_active_at} 早于 7 天前的令牌记录；删除前同步失效对应的认证缓存，
 * 避免数据库令牌已删除但 Redis 缓存仍在短时间内有效的窗口。删除时再次校验空闲条件，
 * 避免清理过程中刚被刷新的令牌被误删。任务通过常见定时任务执行器获取 Redis 分布式锁并记录执行状态。
 */
@Service
public class TokenCleanupService {

    private static final Logger log = LoggerFactory.getLogger(TokenCleanupService.class);

    /** 令牌空闲失效天数 */
    private static final int IDLE_DAYS = 7;

    /** 定时任务定义 */
    private static final SchedulerTaskDefinition TASK_DEFINITION = SchedulerTaskDefinition.builder()
            .taskId("token-cleanup")
            .name("登录令牌清理")
            .cron("0 0 * * * *")
            .lockAtMostFor(Duration.ofMinutes(10))
            .description("删除空闲超过 7 天的登录令牌")
            .build();

    private final UserTokensService userTokensService;

    private final AuthTokenCacheService authTokenCacheService;

    private final SchedulerTaskExecutor schedulerTaskExecutor;

    /**
     * 构造令牌清理任务。
     *
     * @param userTokensService     登录令牌表级服务
     * @param authTokenCacheService 登录令牌认证缓存
     * @param schedulerTaskExecutor 定时任务执行器
     */
    public TokenCleanupService(UserTokensService userTokensService,
                               AuthTokenCacheService authTokenCacheService,
                               SchedulerTaskExecutor schedulerTaskExecutor) {
        this.userTokensService = userTokensService;
        this.authTokenCacheService = authTokenCacheService;
        this.schedulerTaskExecutor = schedulerTaskExecutor;
    }

    /**
     * 应用启动时登记任务，保证任务未执行前也可查询到定义。
     */
    @PostConstruct
    public void registerScheduledTask() {
        schedulerTaskExecutor.register(TASK_DEFINITION);
    }

    /**
     * 每小时通过定时任务执行器触发一次令牌清理。
     */
    @Scheduled(cron = "0 0 * * * *", zone = TimeConstants.ZONE_ID)
    public void scheduledCleanup() {
        schedulerTaskExecutor.execute(TASK_DEFINITION, this::cleanupExpiredTokens);
    }

    /**
     * 查询并删除空闲超过 7 天的令牌。
     */
    public void cleanupExpiredTokens() {
        doCleanup();
    }

    /**
     * 查询并删除空闲超过 7 天的令牌。
     */
    private void doCleanup() {
        LocalDateTime cutoff = LocalDateTime.now(TimeConstants.ZONE).minusDays(IDLE_DAYS);
        List<UserTokens> expiredTokens = userTokensService.list(new QueryWrapper<UserTokens>()
                .lt("last_active_at", cutoff));
        if (expiredTokens == null || expiredTokens.isEmpty()) {
            log.debug("登录令牌清理：无空闲超过 {} 天的令牌", IDLE_DAYS);
            return;
        }

        List<String> tokenValues = expiredTokens.stream()
                .map(UserTokens::getToken)
                .filter(StringUtils::hasText)
                .toList();
        authTokenCacheService.evictTokens(tokenValues);

        List<String> tokenIds = expiredTokens.stream()
                .map(UserTokens::getTokenId)
                .filter(StringUtils::hasText)
                .toList();
        boolean removed = false;
        if (!tokenIds.isEmpty()) {
            // 删除时再次校验last_active_at，防止查询后刚被刷新的令牌被误删
            removed = userTokensService.remove(new QueryWrapper<UserTokens>()
                    .in("token_id", tokenIds)
                    .lt("last_active_at", cutoff));
        }
        if (removed) {
            log.info("登录令牌清理完成：候选 {} 条，失效缓存 {} 条", expiredTokens.size(), tokenValues.size());
        } else {
            log.warn("登录令牌清理未删除记录：候选 {} 条，失效缓存 {} 条",
                    expiredTokens.size(), tokenValues.size());
        }
    }
}
