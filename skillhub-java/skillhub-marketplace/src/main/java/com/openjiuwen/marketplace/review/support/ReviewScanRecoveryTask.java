package com.openjiuwen.marketplace.review.support;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.openjiuwen.marketplace.entity.MarketAssetScans;
import com.openjiuwen.marketplace.entity.MarketReviewFlows;
import com.openjiuwen.marketplace.entity.MarketReviewRecords;
import com.openjiuwen.marketplace.service.MarketAssetScansService;
import com.openjiuwen.marketplace.service.MarketReviewFlowsService;
import com.openjiuwen.marketplace.service.MarketReviewRecordsService;
import com.openjiuwen.marketplace.review.service.ReviewWorkflowService;
import com.openjiuwen.common.constant.TimeConstants;
import com.openjiuwen.common.enums.ReviewStatus;
import com.openjiuwen.common.enums.ScanStatus;
import com.openjiuwen.common.redis.DistributedLock;
import com.openjiuwen.common.redis.RedisKeyConstants;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import java.time.Duration;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Objects;

/**
 * 审核扫描补偿任务：服务重启或线程池异常后重新投递待执行/超时扫描任务。
 */
@Component
@ConditionalOnProperty(name = "skillhub.review.scan.recovery.enabled", havingValue = "true",
        matchIfMissing = true)
public class ReviewScanRecoveryTask {

    private static final Logger log = LoggerFactory.getLogger(ReviewScanRecoveryTask.class);

    /** 单次扫描的审核记录上限，避免一次调度占用过多资源 */
    private static final int RECOVERY_BATCH_SIZE = 100;

    private final MarketReviewRecordsService reviewRecordsService;
    private final MarketAssetScansService assetScansService;
    private final MarketReviewFlowsService reviewFlowsService;
    private final ReviewWorkflowService reviewWorkflowService;
    private final DistributedLock distributedLock;

    /** running 状态超时阈值（毫秒） */
    private final long runningTimeoutMs;

    /** 定时补偿任务分布式锁租约（毫秒），带看门狗自动续期 */
    private final long lockTtlMs;

    /**
     * 构造扫描补偿任务。
     *
     * @param reviewRecordsService  审核记录服务
     * @param assetScansService     扫描记录服务
     * @param reviewFlowsService    审核流程节点服务
     * @param reviewWorkflowService 审核流程执行服务
     * @param distributedLock       公共分布式锁
     * @param runningTimeoutMs      running 状态超时阈值
     * @param lockTtlMs             定时任务锁租约（毫秒）
     */
    public ReviewScanRecoveryTask(MarketReviewRecordsService reviewRecordsService,
                                  MarketAssetScansService assetScansService,
                                  MarketReviewFlowsService reviewFlowsService,
                                  ReviewWorkflowService reviewWorkflowService,
                                  DistributedLock distributedLock,
                                  @Value("${skillhub.review.scan.recovery.running-timeout-ms:900000}")
                                  long runningTimeoutMs,
                                  @Value("${skillhub.review.scan.lock-ttl-ms:60000}") long lockTtlMs) {
        this.reviewRecordsService = reviewRecordsService;
        this.assetScansService = assetScansService;
        this.reviewFlowsService = reviewFlowsService;
        this.reviewWorkflowService = reviewWorkflowService;
        this.distributedLock = distributedLock;
        this.runningTimeoutMs = Math.max(runningTimeoutMs, 1000L);
        this.lockTtlMs = Math.max(lockTtlMs, 3000L);
    }

    /**
     * 定时扫描处于 scanning 且需要恢复的审核记录并重新投递。
     */
    @Scheduled(fixedDelayString = "${skillhub.review.scan.recovery.fixed-delay-ms:60000}")
    public void recover() {
        String lockKey = RedisKeyConstants.LOCK_REVIEW_SCAN_RECOVERY;
        String lockValue = distributedLock.tryLockAutoRenewal(lockKey, lockTtlMs);
        if (lockValue == null) {
            log.debug("未获取到审核扫描补偿任务分布式锁，跳过本轮执行");
            return;
        }
        try {
            List<MarketReviewRecords> reviews = reviewRecordsService.list(
                    new LambdaQueryWrapper<MarketReviewRecords>()
                            .eq(MarketReviewRecords::getStatus, ReviewStatus.SCANNING.getCode())
                            .orderByAsc(MarketReviewRecords::getUpdateTime)
                            .last("LIMIT " + RECOVERY_BATCH_SIZE));
            for (MarketReviewRecords review : reviews) {
                if (needRecovery(review)) {
                    log.info("补偿任务重新投递审核扫描 reviewId={}", review.getReviewRecordId());
                    reviewWorkflowService.dispatchPendingScan(review.getReviewRecordId());
                }
            }
        } finally {
            distributedLock.unlockAutoRenewal(lockKey, lockValue);
        }
    }

    /**
     * 判断审核记录是否需要重新投递。
     *
     * <p>除 pending、超时 running 外，还需覆盖“所有扫描已结束但审核状态仍为 scanning”的情况：
     * 服务可能在上次扫描结果落库后、刷新审核状态前宕机。存在阻塞失败节点时等待人工处理
     * （外部扫描重试或内置扫描失败手工驳回），不自动恢复；不存在阻塞失败且无 pending/running 时
     * 重新投递以推进审核状态。
     *
     * @param review 审核记录
     * @return 需要恢复返回 true
     */
    private boolean needRecovery(MarketReviewRecords review) {
        List<MarketAssetScans> scans = assetScansService.list(
                new LambdaQueryWrapper<MarketAssetScans>()
                        .eq(MarketAssetScans::getRunId, review.getReviewRecordId()));
        if (scans.isEmpty()) {
            return true;
        }
        List<MarketReviewFlows> nodes = listFlowNodes(review.getFlowId());
        LocalDateTime staleBefore = LocalDateTime.now(TimeConstants.ZONE).minus(Duration.ofMillis(runningTimeoutMs));
        boolean hasRunning = false;
        boolean hasBlockingFailure = false;
        for (MarketAssetScans scan : scans) {
            if (ScanStatus.PENDING.getCode().equals(scan.getStatus())) {
                return true;
            }
            if (ScanStatus.RUNNING.getCode().equals(scan.getStatus())) {
                hasRunning = true;
                LocalDateTime started = scan.getStartedAt() != null ? scan.getStartedAt() : scan.getCreateTime();
                if (started == null || started.isBefore(staleBefore)) {
                    return true;
                }
            }
            if (ScanStatus.FAILED.getCode().equals(scan.getStatus()) && isBlocking(nodes, scan)) {
                hasBlockingFailure = true;
            }
        }
        return !hasRunning && !hasBlockingFailure;
        // 所有扫描已结束且不存在阻塞失败，重新投递以将 reviewing 从 scanning 推进到 pending
    }

    /**
     * 查询审核流程节点。
     *
     * @param flowId 流程 ID
     * @return 流程节点列表
     */
    private List<MarketReviewFlows> listFlowNodes(String flowId) {
        if (flowId == null || flowId.isBlank()) {
            return List.of();
        }
        return reviewFlowsService.list(new LambdaQueryWrapper<MarketReviewFlows>()
                .eq(MarketReviewFlows::getFlowId, flowId));
    }

    /**
     * 判断失败扫描记录是否属于阻塞节点；内置扫描或节点缺失按阻塞处理。
     *
     * @param nodes 流程节点列表
     * @param scan  扫描记录
     * @return 阻塞返回 true
     */
    private boolean isBlocking(List<MarketReviewFlows> nodes, MarketAssetScans scan) {
        if (scan.getEndpointId() == null) {
            return true;
        }
        MarketReviewFlows node = nodes.stream()
                .filter(item -> Objects.equals(item.getEndpointId(), scan.getEndpointId()))
                .findFirst()
                .orElse(null);
        return node == null || !Integer.valueOf(0).equals(node.getBlockOnFail());
    }
}
