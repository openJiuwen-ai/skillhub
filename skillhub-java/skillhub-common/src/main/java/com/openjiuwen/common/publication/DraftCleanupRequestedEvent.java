package com.openjiuwen.common.publication;

import com.openjiuwen.common.redis.RedisKeyConstants;
import java.time.Duration;
import java.time.LocalDateTime;

/**
 * 治理任务同步触发资产模块清理；仅为进程内事件，不作为HTTP入参或异步消息使用。
 * @param cutoff 本轮固定的过期截止时间，早于执行时间至少30天
 * @param batchSize 每批候选数量，1至100
 * @param lockOwner 本轮Redis租约拥有者，资产处理器每批及每条执行前确认并续租
 */
public record DraftCleanupRequestedEvent(LocalDateTime cutoff, int batchSize, String lockOwner) {
    /** 调度器及同步处理器共享同一技术租约，不拼接原始Redis key。 */
    public static final String LOCK_KEY = RedisKeyConstants.LOCK_DRAFT_CLEANUP;
    /** 五分钟租约，每条事务前续租，进程退出后可自动过期。 */
    public static final Duration LEASE = Duration.ofMinutes(5);
}
