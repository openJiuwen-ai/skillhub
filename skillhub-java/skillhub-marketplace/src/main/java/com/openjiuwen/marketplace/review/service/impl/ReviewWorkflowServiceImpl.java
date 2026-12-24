package com.openjiuwen.marketplace.review.service.impl;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper;
import com.baomidou.mybatisplus.core.toolkit.IdWorker;
import com.openjiuwen.common.constant.TimeConstants;
import com.openjiuwen.common.enums.Lifecycle;
import com.openjiuwen.common.enums.ModerationStatus;
import com.openjiuwen.common.enums.PublishResult;
import com.openjiuwen.common.enums.ReviewStatus;
import com.openjiuwen.common.enums.ScanStatus;
import com.openjiuwen.common.error.BizException;
import com.openjiuwen.common.error.CommonErrorCode;
import com.openjiuwen.common.redis.DistributedLock;
import com.openjiuwen.common.publication.ReviewDecisionEvent;
import com.openjiuwen.common.redis.RedisKeyConstants;
import com.openjiuwen.common.search.AssetIndexChangedEvent;
import com.openjiuwen.marketplace.entity.MarketAssetScans;
import com.openjiuwen.common.data.entity.MarketAssetVersions;
import com.openjiuwen.common.data.entity.MarketAssets;
import com.openjiuwen.marketplace.entity.MarketReviewFlows;
import com.openjiuwen.marketplace.entity.MarketReviewRecords;
import com.openjiuwen.marketplace.entity.MarketScanEndpoints;
import com.openjiuwen.marketplace.service.MarketAssetScansService;
import com.openjiuwen.common.data.service.MarketAssetVersionsService;
import com.openjiuwen.common.data.service.MarketAssetsService;
import com.openjiuwen.marketplace.service.MarketReviewFlowsService;
import com.openjiuwen.marketplace.service.MarketReviewRecordsService;
import com.openjiuwen.marketplace.service.MarketScanEndpointsService;
import com.openjiuwen.marketplace.review.engine.BuiltInCodeScanner;
import com.openjiuwen.marketplace.review.engine.ReviewStateMachine;
import com.openjiuwen.marketplace.review.engine.ReviewSubmitCommand;
import com.openjiuwen.marketplace.review.engine.ReviewTarget;
import com.openjiuwen.marketplace.review.engine.ScanNodeDispatcher;
import com.openjiuwen.marketplace.review.engine.ScanNodeResult;
import com.openjiuwen.marketplace.review.support.ReviewHistorySnapshotWriter;
import com.openjiuwen.marketplace.review.support.ReviewOperationLockGuard;
import com.openjiuwen.marketplace.review.service.ReviewWorkflowService;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.core.task.TaskRejectedException;
import org.springframework.scheduling.concurrent.ThreadPoolTaskExecutor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.transaction.support.TransactionTemplate;

import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

/**
 * 审核流程状态机与扫描节点执行器实现。
 *
 * <p>送审登记在一个事务内完成，事务提交后把内置代码扫描与外部扫描节点投递到独立线程池异步执行；
 * 内置扫描固定第一个执行；阻塞节点失败时审核保持扫描中，非阻塞节点失败则记录失败并继续后续节点；
 * 内置扫描失败不可人工通过、不可重试，审核员只能手工驳回并写入审核人、原因和历史快照；
 * 外部扫描失败按节点阻塞配置处理，人工审核通过/驳回时写入历史快照；
 * 审核通过同步版本发布结果与首次发布资产生命周期，审核驳回标记版本发布失败。
 */
@Service
public class ReviewWorkflowServiceImpl implements ReviewWorkflowService {

    private static final Logger log = LoggerFactory.getLogger(ReviewWorkflowServiceImpl.class);

    /** 扫描错误信息最大长度 */
    private static final int MAX_SCAN_ERROR_LENGTH = 2000;

    private final MarketAssetsService assetsService;
    private final MarketAssetVersionsService versionsService;
    private final MarketReviewRecordsService reviewRecordsService;
    private final MarketReviewFlowsService reviewFlowsService;
    private final MarketScanEndpointsService scanEndpointsService;
    private final MarketAssetScansService assetScansService;
    private final ScanNodeDispatcher scanNodeDispatcher;
    private final BuiltInCodeScanner builtInCodeScanner;
    private final ReviewHistorySnapshotWriter historySnapshotWriter;
    private final ThreadPoolTaskExecutor reviewScanExecutor;
    private final DistributedLock distributedLock;
    private final ReviewOperationLockGuard operationLockGuard;
    /** 审核扫描任务分布式锁租约（毫秒），带看门狗自动续期 */
    private final long scanLockTtlMs;
    private final TransactionTemplate transactionTemplate;
    private final ApplicationEventPublisher events;

    /** 同一审核记录同时只允许一个本机扫描任务，避免重复执行；跨实例由状态机与补偿任务兜底 */
    private final Set<String> inFlightReviews = ConcurrentHashMap.newKeySet();

    /**
     * 构造审核流程执行器。
     *
     * @param assetsService        资产服务
     * @param versionsService      版本服务
     * @param reviewRecordsService 审核记录服务
     * @param reviewFlowsService   审核流程节点服务
     * @param scanEndpointsService 扫描服务配置服务
     * @param assetScansService      扫描记录服务
     * @param scanNodeDispatcher     扫描节点调度器
     * @param builtInCodeScanner    内置代码扫描执行器
     * @param historySnapshotWriter 审核历史快照写入器
     * @param reviewScanExecutor    审核扫描线程池
     * @param distributedLock       公共分布式锁
     * @param operationLockGuard    审核写操作锁辅助组件
     * @param scanLockTtlMs         审核扫描任务锁租约（毫秒）
     * @param transactionManager    事务管理器
     * @param events                事务事件发布器
     */
    public ReviewWorkflowServiceImpl(MarketAssetsService assetsService,
                                     MarketAssetVersionsService versionsService,
                                     MarketReviewRecordsService reviewRecordsService,
                                     MarketReviewFlowsService reviewFlowsService,
                                     MarketScanEndpointsService scanEndpointsService,
                                     MarketAssetScansService assetScansService,
                                     ScanNodeDispatcher scanNodeDispatcher,
                                     BuiltInCodeScanner builtInCodeScanner,
                                     ReviewHistorySnapshotWriter historySnapshotWriter,
                                     @Qualifier("reviewScanExecutor") ThreadPoolTaskExecutor reviewScanExecutor,
                                     DistributedLock distributedLock,
                                     ReviewOperationLockGuard operationLockGuard,
                                     @Value("${skillhub.review.scan.lock-ttl-ms:60000}") long scanLockTtlMs,
                                     PlatformTransactionManager transactionManager,
                                     ApplicationEventPublisher events) {
        this.assetsService = assetsService;
        this.versionsService = versionsService;
        this.reviewRecordsService = reviewRecordsService;
        this.reviewFlowsService = reviewFlowsService;
        this.scanEndpointsService = scanEndpointsService;
        this.assetScansService = assetScansService;
        this.scanNodeDispatcher = scanNodeDispatcher;
        this.builtInCodeScanner = builtInCodeScanner;
        this.historySnapshotWriter = historySnapshotWriter;
        this.reviewScanExecutor = reviewScanExecutor;
        this.distributedLock = distributedLock;
        this.operationLockGuard = operationLockGuard;
        this.scanLockTtlMs = Math.max(scanLockTtlMs, 3000L);
        this.transactionTemplate = new TransactionTemplate(transactionManager);
        this.events = events;
    }

    /**
     * 送审：登记审核记录与扫描记录，更新版本为待审，再串行执行扫描节点。
     *
     * @param command 送审命令
     * @return 送审后的审核记录
     */
    @Override
    public MarketReviewRecords submit(ReviewSubmitCommand command) {
        if (command == null) {
            throw new BizException(CommonErrorCode.PARAM_INVALID, "送审命令不能为空");
        }
        String assetId = requireText(command.assetId(), "资产 ID 不能为空");
        String versionId = requireText(command.versionId(), "版本 ID 不能为空");
        String writeLock = operationLockGuard.lockOrThrow(RedisKeyConstants.LOCK_REVIEW_WRITE);
        try {
        MarketAssets asset = assetsService.getById(assetId);
        if (asset == null) {
            throw new BizException(CommonErrorCode.NOT_FOUND, "资产不存在");
        }
        MarketAssetVersions version = versionsService.getById(versionId);
        if (version == null) {
            throw new BizException(CommonErrorCode.NOT_FOUND, "版本不存在");
        }
        if (!Objects.equals(asset.getAssetId(), version.getAssetId())) {
            throw new BizException(CommonErrorCode.BUSINESS_ERROR, "版本不属于该资产");
        }
        ReviewStateMachine.assertCanSubmit(
                ReviewStateMachine.moderationStatus(version.getModerationStatus()));
        if (hasActiveReview(versionId)) {
            throw new BizException(CommonErrorCode.CONFLICT, "该版本已有进行中的审核");
        }
        String flowId = trimToNull(command.flowId());
        String flowName = null;
        List<MarketReviewFlows> activeNodes = List.of();
        if (flowId != null) {
            List<MarketReviewFlows> flowNodes = listSortedFlowNodes(flowId);
            if (flowNodes.isEmpty()) {
                throw new BizException(CommonErrorCode.NOT_FOUND, "审核流程不存在");
            }
            flowName = flowNodes.get(0).getFlowName();
            activeNodes = flowNodes.stream()
                    .filter(node -> Integer.valueOf(1).equals(node.getEnabled()))
                    .toList();
        }
        LocalDateTime now = now();
        String reviewId = IdWorker.getIdStr();
        MarketReviewRecords review = MarketReviewRecords.builder()
                .reviewRecordId(reviewId)
                .assetId(assetId)
                .versionId(versionId)
                .flowId(flowId)
                .flowName(flowName)
                .status(ReviewStatus.SCANNING.getCode())
                .createdBy(asset.getPublisherId())
                .createTime(now)
                .updateTime(now)
                .build();
        List<MarketAssetScans> scans = new ArrayList<>();
        // 内置代码扫描固定作为第一个扫描节点，endpoint_id 为空
        scans.add(MarketAssetScans.builder()
                .scanId(IdWorker.getIdStr())
                .assetId(assetId)
                .versionId(versionId)
                .runId(reviewId)
                .endpointId(null)
                .status(ScanStatus.PENDING.getCode())
                .createTime(now)
                .build());
        for (MarketReviewFlows node : activeNodes) {
            scans.add(MarketAssetScans.builder()
                    .scanId(IdWorker.getIdStr())
                    .assetId(assetId)
                    .versionId(versionId)
                    .runId(reviewId)
                    .endpointId(node.getEndpointId())
                    .status(ScanStatus.PENDING.getCode())
                    .createTime(now)
                    .build());
        }
        version.setModerationStatus(ModerationStatus.PENDING.getCode());
        version.setReviewRecordId(reviewId);
        // 送审属于系统流转，按 DDL 口径清空最后修改人，仅保留审核操作人字段为重审人
        version.setUpdateBy(null);
        version.setUpdateTime(now);
        transactionTemplate.executeWithoutResult(status -> {
            reviewRecordsService.save(review);
            if (!scans.isEmpty()) {
                assetScansService.saveBatch(scans);
            }
            versionsService.updateById(version);
        });
        log.info("送审登记完成 reviewId={}, assetId={}, versionId={}, flowId={}, scanCount={}",
                reviewId, assetId, versionId, flowId, scans.size());
        dispatchAfterCommit(reviewId, null);
        return review;
        } finally {
            operationLockGuard.unlockAfterTransaction(RedisKeyConstants.LOCK_REVIEW_WRITE, writeLock);
        }
    }

    /**
     * 重试失败的扫描节点，并继续执行后续待执行节点。
     *
     * @param reviewId 审核记录 ID
     * @param scanId   扫描记录 ID
     */
    @Override
    public void retryFailedNode(String reviewId, String scanId) {
        String id = requireText(reviewId, "审核记录 ID 不能为空");
        String failedScanId = requireText(scanId, "扫描记录 ID 不能为空");
        String operationLockKey = RedisKeyConstants.LOCK_REVIEW_OPERATION_PREFIX + id;
        String operationLock = operationLockGuard.lockOrThrow(operationLockKey);
        try {
        MarketReviewRecords review = requireReview(id);
        ReviewStatus reviewStatus = ReviewStateMachine.reviewStatus(review.getStatus());
        if (reviewStatus == ReviewStatus.APPROVED || reviewStatus == ReviewStatus.REJECTED) {
            throw new BizException(CommonErrorCode.CONFLICT, "审核已审结，不能重试扫描节点");
        }
        List<MarketAssetScans> scans = listScans(id);
        int failedIndex = -1;
        for (int i = 0; i < scans.size(); i++) {
            if (failedScanId.equals(scans.get(i).getScanId())) {
                failedIndex = i;
                break;
            }
        }
        if (failedIndex < 0) {
            throw new BizException(CommonErrorCode.NOT_FOUND, "扫描记录不存在");
        }
        MarketAssetScans failedScan = scans.get(failedIndex);
        if (!Objects.equals(id, failedScan.getRunId())) {
            throw new BizException(CommonErrorCode.NOT_FOUND, "扫描记录不存在");
        }
        if (ReviewStateMachine.scanStatus(failedScan.getStatus()) != ScanStatus.FAILED) {
            throw new BizException(CommonErrorCode.CONFLICT, "仅允许重试失败的扫描节点");
        }
        if (failedScan.getEndpointId() == null) {
            throw new BizException(CommonErrorCode.CONFLICT, "内置代码扫描失败不可重试，请修正资产包后重新上传");
        }
        // 重试只负责校验并异步投递，扫描节点结果由后台线程更新
        if (!dispatchScanAsync(id, failedScanId)) {
            throw new BizException(CommonErrorCode.SERVICE_UNAVAILABLE,
                    "扫描任务繁忙，暂时无法投递重试，请稍后重试");
        }
        log.info("失败扫描节点已投递异步重试 reviewId={}, scanId={}", id, failedScanId);
        } finally {
            operationLockGuard.unlockNow(operationLockKey, operationLock);
        }
    }

    /**
     * 投递已有审核记录的扫描任务，上传提交后监听及定时补偿共用同一异步、互斥和去重边界。
     *
     * @param reviewId 审核记录 ID
     */
    @Override
    public void dispatchPendingScan(String reviewId) {
        String id = trimToNull(reviewId);
        if (id == null) {
            return;
        }
        if (!dispatchScanAsync(id, null)) {
            log.info("审核扫描投递未成功，等待下一轮补偿 reviewId={}", id);
        }
    }

    /**
     * 事务提交后投递扫描任务；没有活动事务时直接投递。
     *
     * @param reviewId    审核记录 ID
     * @param retryScanId 重试的失败扫描记录 ID，正常扫描为空
     */
    private void dispatchAfterCommit(String reviewId, String retryScanId) {
        if (TransactionSynchronizationManager.isSynchronizationActive()
                && TransactionSynchronizationManager.isActualTransactionActive()) {
            TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
                @Override
                public void afterCommit() {
                    if (!dispatchScanAsync(reviewId, retryScanId)) {
                        log.info("送审扫描任务投递未成功，等待补偿任务重试 reviewId={}", reviewId);
                    }
                }
            });
        } else if (!dispatchScanAsync(reviewId, retryScanId)) {
            log.info("送审扫描任务投递未成功，等待补偿任务重试 reviewId={}", reviewId);
        }
    }

    /**
     * 投递异步扫描任务；投递前先获取审核记录分布式锁，本地已有任务或锁获取失败时返回 false。
     *
     * @param reviewId    审核记录 ID
     * @param retryScanId 重试的失败扫描记录 ID，正常扫描为空
     * @return 成功投递返回 true
     */
    private boolean dispatchScanAsync(String reviewId, String retryScanId) {
        if (!inFlightReviews.add(reviewId)) {
            log.info("审核记录已有本地扫描任务执行中，跳过重复投递 reviewId={}", reviewId);
            return false;
        }
        String lockKey = RedisKeyConstants.LOCK_REVIEW_SCAN_PREFIX + reviewId;
        String lockValue;
        try {
            lockValue = distributedLock.tryLockAutoRenewal(lockKey, scanLockTtlMs);
        } catch (RuntimeException ex) {
            inFlightReviews.remove(reviewId);
            log.error("获取审核扫描分布式锁失败 reviewId={}", reviewId, ex);
            return false;
        }
        if (lockValue == null) {
            inFlightReviews.remove(reviewId);
            log.info("其他实例正在执行该审核扫描，跳过重复任务 reviewId={}", reviewId);
            return false;
        }
        try {
            reviewScanExecutor.execute(() -> {
                try {
                    executeScanTask(reviewId, retryScanId);
                } catch (Exception ex) {
                    log.error("异步执行审核扫描任务失败 reviewId={}, retryScanId={}", reviewId, retryScanId, ex);
                } finally {
                    distributedLock.unlockAutoRenewal(lockKey, lockValue);
                    inFlightReviews.remove(reviewId);
                }
            });
            return true;
        } catch (TaskRejectedException ex) {
            distributedLock.unlockAutoRenewal(lockKey, lockValue);
            inFlightReviews.remove(reviewId);
            log.warn("审核扫描线程池已满，任务等待补偿任务重试 reviewId={}, retryScanId={}",
                    reviewId, retryScanId);
            return false;
        } catch (RuntimeException ex) {
            distributedLock.unlockAutoRenewal(lockKey, lockValue);
            inFlightReviews.remove(reviewId);
            log.error("提交审核扫描任务失败 reviewId={}, retryScanId={}", reviewId, retryScanId, ex);
            return false;
        }
    }

    /**
     * 异步扫描任务入口：加载最新审核记录与扫描记录后顺序执行待执行节点。
     *
     * @param reviewId    审核记录 ID
     * @param retryScanId 重试的失败扫描记录 ID，可为空
     */
    private void executeScanTask(String reviewId, String retryScanId) {
        MarketReviewRecords review = reviewRecordsService.getById(reviewId);
        if (review == null) {
            log.warn("异步扫描任务未找到审核记录 reviewId={}", reviewId);
            return;
        }
        ReviewStatus status = ReviewStateMachine.reviewStatus(review.getStatus());
        if (status == ReviewStatus.APPROVED || status == ReviewStatus.REJECTED) {
            log.info("审核已审结，跳过异步扫描 reviewId={}, status={}", reviewId, status.getCode());
            return;
        }
        List<MarketAssetScans> scans = listScans(reviewId);
        List<MarketReviewFlows> nodes = loadActiveNodes(review);
        executePendingScans(review, scans, nodes, retryScanId);
    }

    /**
     * 人工审核通过。
     *
     * @param reviewId   审核记录 ID
     * @param reviewerId 审核人用户 ID
     */
    @Override
    @Transactional(rollbackFor = Exception.class)
    public void approve(String reviewId, String reviewerId) {
        String id = requireText(reviewId, "审核记录 ID 不能为空");
        String reviewer = requireText(reviewerId, "审核人 ID 不能为空");
        String lockKey = RedisKeyConstants.LOCK_REVIEW_OPERATION_PREFIX + id;
        String lockValue = operationLockGuard.lockOrThrow(lockKey);
        try {
        MarketReviewRecords review = requireReview(id);
        if (hasFailedBuiltInScan(listScans(id))) {
            throw new BizException(CommonErrorCode.CONFLICT, "内置代码扫描未通过，不能人工通过，只能驳回");
        }
        ReviewStateMachine.transitionReview(ReviewStateMachine.reviewStatus(review.getStatus()),
                ReviewStatus.APPROVED);
        assertNoBlockingScan(review);
        MarketAssets asset = requireReviewAsset(review);
        MarketAssetVersions version = requireVersion(review.getVersionId());
        ReviewStateMachine.assertCanDecide(
                ReviewStateMachine.moderationStatus(version.getModerationStatus()));
        LocalDateTime now = now();
        review.setStatus(ReviewStatus.APPROVED.getCode());
        review.setReviewerId(reviewer);
        review.setReviewedAt(now);
        review.setRejectReason(null);
        review.setUpdateBy(reviewer);
        review.setUpdateTime(now);
        version.setModerationStatus(ModerationStatus.APPROVED.getCode());
        version.setPublishResult(PublishResult.SUCCESS.getCode());
        version.setUpdateBy(reviewer);
        version.setUpdateTime(now);
        updateReviewAndVersion(review, version);
        publishAssetIfDraft(asset, reviewer, now);
        historySnapshotWriter.write(review);
        events.publishEvent(new AssetIndexChangedEvent(List.of(asset.getAssetId())));
        events.publishEvent(new ReviewDecisionEvent(review.getReviewRecordId(), asset.getAssetId(),
                version.getVersionId(), asset.getName(), asset.getDisplayName(), version.getVersion(),
                asset.getPublisherId(), reviewer, ReviewStatus.APPROVED, null));
        log.info("人工审核通过 reviewId={}, reviewerId={}", id, reviewer);
        } finally {
            operationLockGuard.unlockAfterTransaction(lockKey, lockValue);
        }
    }

    /**
     * 人工审核驳回。
     *
     * @param reviewId     审核记录 ID
     * @param reviewerId   审核人用户 ID
     * @param rejectReason 驳回原因
     */
    @Override
    @Transactional(rollbackFor = Exception.class)
    public void reject(String reviewId, String reviewerId, String rejectReason) {
        String id = requireText(reviewId, "审核记录 ID 不能为空");
        String reviewer = requireText(reviewerId, "审核人 ID 不能为空");
        String reason = requireText(rejectReason, "驳回必须填写原因");
        String lockKey = RedisKeyConstants.LOCK_REVIEW_OPERATION_PREFIX + id;
        String lockValue = operationLockGuard.lockOrThrow(lockKey);
        try {
        MarketReviewRecords review = requireReview(id);
        ReviewStatus currentStatus = ReviewStateMachine.reviewStatus(review.getStatus());
        List<MarketAssetScans> scans = listScans(id);
        boolean scanningReject = currentStatus == ReviewStatus.SCANNING && hasFailedBuiltInScan(scans);
        if (!scanningReject) {
            assertNoBlockingScan(review);
        }
        ReviewStateMachine.transitionReview(currentStatus, ReviewStatus.REJECTED, scanningReject);
        MarketAssets asset = requireReviewAsset(review);
        MarketAssetVersions version = requireVersion(review.getVersionId());
        ReviewStateMachine.assertCanDecide(
                ReviewStateMachine.moderationStatus(version.getModerationStatus()));
        LocalDateTime now = now();
        review.setStatus(ReviewStatus.REJECTED.getCode());
        review.setReviewerId(reviewer);
        review.setReviewedAt(now);
        review.setRejectReason(reason);
        review.setUpdateBy(reviewer);
        review.setUpdateTime(now);
        version.setModerationStatus(ModerationStatus.REJECTED.getCode());
        version.setPublishResult(PublishResult.FAILED.getCode());
        version.setUpdateBy(reviewer);
        version.setUpdateTime(now);
        updateReviewAndVersion(review, version);
        historySnapshotWriter.write(review);
        events.publishEvent(new ReviewDecisionEvent(review.getReviewRecordId(), asset.getAssetId(),
                version.getVersionId(), asset.getName(), asset.getDisplayName(), version.getVersion(),
                asset.getPublisherId(), reviewer, ReviewStatus.REJECTED, reason));
        log.info("人工审核驳回 reviewId={}, reviewerId={}", id, reviewer);
        } finally {
            operationLockGuard.unlockAfterTransaction(lockKey, lockValue);
        }
    }

    /**
     * 顺序执行所有待执行扫描节点，遇到阻塞失败即停止并刷新审核状态。
     *
     * @param review      审核记录
     * @param scans       扫描记录列表（内置扫描在前，其后按创建顺序）
     * @param nodes       流程节点列表（按排序号升序）
     * @param retryScanId 需要重试的失败扫描记录 ID，正常扫描为空
     */
    private void executePendingScans(MarketReviewRecords review, List<MarketAssetScans> scans,
                                     List<MarketReviewFlows> nodes, String retryScanId) {
        ReviewTarget target = buildTarget(review);
        for (MarketAssetScans scan : scans) {
            ScanStatus status = ReviewStateMachine.scanStatus(scan.getStatus());
            if (status == ScanStatus.DONE) {
                continue;
            }
            MarketReviewFlows node = resolveNode(nodes, scan);
            if (retryScanId != null && retryScanId.equals(scan.getScanId())) {
                if (status != ScanStatus.FAILED) {
                    log.info("重试目标扫描记录状态已变化，跳过重试 scanId={}, status={}",
                            scan.getScanId(), scan.getStatus());
                    continue;
                }
                boolean blockingFailure = executeScan(scan, node, target);
                if (blockingFailure) {
                    return;
                }
                continue;
            }
            if (status == ScanStatus.FAILED) {
                if (isBlocking(node)) {
                    return;
                }
                continue;
            }
            if (status == ScanStatus.PENDING) {
                boolean blockingFailure = executeScan(scan, node, target);
                if (blockingFailure) {
                    return;
                }
                continue;
            }
            log.warn("扫描记录处于非预期状态，停止后续节点执行 scanId={}, status={}",
                    scan.getScanId(), scan.getStatus());
            return;
        }
        refreshReviewStatus(review, scans, nodes);
    }

    /**
     * 执行单条扫描记录并更新扫描状态与结果。
     *
     * @param scan   扫描记录（来源状态为待执行或失败）
     * @param node   对应流程节点，可为 null
     * @param target 扫描目标信息
     * @return 是否因阻塞失败而需要停止后续节点
     */
    private boolean executeScan(MarketAssetScans scan, MarketReviewFlows node, ReviewTarget target) {
        ScanStatus currentStatus = ReviewStateMachine.scanStatus(scan.getStatus());
        ReviewStateMachine.transitionScan(currentStatus, ScanStatus.RUNNING);
        LocalDateTime startedAt = now();
        scan.setStatus(ScanStatus.RUNNING.getCode());
        scan.setStartedAt(startedAt);
        scan.setFinishedAt(null);
        scan.setVerdict(null);
        scan.setError(null);
        updateScan(scan);
        ScanNodeResult result;
        if (scan.getEndpointId() == null) {
            result = builtInCodeScanner.scan(target);
        } else if (node == null || node.getEndpointId() == null) {
            result = ScanNodeResult.failure("审核流程节点或扫描服务引用不存在");
        } else {
            MarketScanEndpoints endpoint = scanEndpointsService.getById(node.getEndpointId());
            if (endpoint == null) {
                result = ScanNodeResult.failure("扫描服务不存在: " + node.getEndpointId());
            } else {
                result = scanNodeDispatcher.execute(endpoint, target);
            }
        }
        LocalDateTime finishedAt = now();
        boolean success = result.success();
        ReviewStateMachine.transitionScan(ScanStatus.RUNNING, success ? ScanStatus.DONE : ScanStatus.FAILED);
        scan.setStatus(success ? ScanStatus.DONE.getCode() : ScanStatus.FAILED.getCode());
        scan.setVerdict(success ? result.verdict() : null);
        scan.setError(success ? null : truncate(result.error(), MAX_SCAN_ERROR_LENGTH));
        scan.setFinishedAt(finishedAt);
        updateScan(scan);
        boolean blockingFailure = !success && isBlocking(node);
        if (blockingFailure) {
            log.warn("扫描节点阻塞失败，审核保持扫描中 reviewId={}, scanId={}, endpointId={}, error={}",
                    scan.getRunId(), scan.getScanId(), scan.getEndpointId(), scan.getError());
        }
        return blockingFailure;
    }

    /**
     * 所有扫描节点完成且不存在阻塞失败时，将审核记录从扫描中转为待审核。
     *
     * @param review 审核记录
     * @param scans  扫描记录列表
     * @param nodes  流程节点列表
     */
    private void refreshReviewStatus(MarketReviewRecords review, List<MarketAssetScans> scans,
                                     List<MarketReviewFlows> nodes) {
        for (MarketAssetScans scan : scans) {
            ScanStatus status = ReviewStateMachine.scanStatus(scan.getStatus());
            if (status == ScanStatus.PENDING || status == ScanStatus.RUNNING) {
                return;
            }
            if (status == ScanStatus.FAILED && isBlocking(resolveNode(nodes, scan))) {
                return;
            }
        }
        ReviewStatus current = ReviewStateMachine.reviewStatus(review.getStatus());
        if (current == ReviewStatus.SCANNING) {
            ReviewStateMachine.transitionReview(current, ReviewStatus.PENDING);
            review.setStatus(ReviewStatus.PENDING.getCode());
            // 扫描完成自动流转属于系统流转，按 DDL 口径清空最后修改人
            review.setUpdateBy(null);
            review.setUpdateTime(now());
            updateReview(review);
            log.info("扫描节点全部完成，审核进入待审核 reviewId={}", review.getReviewRecordId());
        }
    }

    /**
     * 校验没有未完成扫描或阻塞失败的扫描节点。
     *
     * @param review 审核记录
     */
    private void assertNoBlockingScan(MarketReviewRecords review) {
        List<MarketAssetScans> scans = listScans(review.getReviewRecordId());
        if (scans.isEmpty()) {
            return;
        }
        List<MarketReviewFlows> nodes = loadActiveNodes(review);
        for (MarketAssetScans scan : scans) {
            ScanStatus status = ReviewStateMachine.scanStatus(scan.getStatus());
            if (status == ScanStatus.PENDING || status == ScanStatus.RUNNING) {
                throw new BizException(CommonErrorCode.CONFLICT, "存在未完成的扫描节点，不能进行人工审核");
            }
            if (status == ScanStatus.FAILED && isBlocking(resolveNode(nodes, scan))) {
                throw new BizException(CommonErrorCode.CONFLICT, "存在阻塞的失败扫描节点，不能人工通过");
            }
        }
    }

    /**
     * 判断审核记录是否存在失败的内置扫描（内置扫描记录 endpoint_id 为空且状态为 failed）。
     *
     * @param scans 扫描记录列表
     * @return 存在内置扫描失败返回 true
     */
    private boolean hasFailedBuiltInScan(List<MarketAssetScans> scans) {
        return scans.stream().anyMatch(scan -> scan.getEndpointId() == null
                && ScanStatus.FAILED.getCode().equals(scan.getStatus()));
    }

    /**
     * 获取审核记录关联的资产，供审核决策后的发布生命周期处理使用。
     *
     * @param review 审核记录
     * @return 审核记录关联的资产
     */
    private MarketAssets requireReviewAsset(MarketReviewRecords review) {
        MarketAssets asset = assetsService.getById(review.getAssetId());
        if (asset == null) {
            throw new BizException(CommonErrorCode.NOT_FOUND, "资产不存在");
        }
        return asset;
    }

    /**
     * 首次发布版本审核通过时把资产从草稿流转为已发布；已发布或已下架等资产保持原生命周期。
     *
     * @param asset    资产记录
     * @param reviewer 审核人用户 ID
     * @param now      当前时间
     */
    private void publishAssetIfDraft(MarketAssets asset, String reviewer, LocalDateTime now) {
        if (!Lifecycle.DRAFT.getCode().equals(asset.getLifecycle())) {
            return;
        }
        boolean updated = assetsService.update(new LambdaUpdateWrapper<MarketAssets>()
                .eq(MarketAssets::getAssetId, asset.getAssetId())
                .eq(MarketAssets::getLifecycle, Lifecycle.DRAFT.getCode())
                .set(MarketAssets::getLifecycle, Lifecycle.PUBLISHED.getCode())
                .set(MarketAssets::getUpdateBy, reviewer)
                .set(MarketAssets::getUpdateTime, now));
        if (!updated) {
            throw new BizException(CommonErrorCode.CONFLICT, "资产状态已变化，请刷新后重试");
        }
        asset.setLifecycle(Lifecycle.PUBLISHED.getCode());
        asset.setUpdateBy(reviewer);
        asset.setUpdateTime(now);
    }

    /**
     * 查询审核记录，不存在时抛出业务异常。
     *
     * @param reviewId 审核记录 ID
     * @return 审核记录
     */
    private MarketReviewRecords requireReview(String reviewId) {
        MarketReviewRecords review = reviewRecordsService.getById(reviewId);
        if (review == null) {
            throw new BizException(CommonErrorCode.NOT_FOUND, "审核记录不存在");
        }
        return review;
    }

    /**
     * 查询版本，不存在时抛出业务异常。
     *
     * @param versionId 版本 ID
     * @return 版本
     */
    private MarketAssetVersions requireVersion(String versionId) {
        MarketAssetVersions version = versionsService.getById(versionId);
        if (version == null) {
            throw new BizException(CommonErrorCode.NOT_FOUND, "版本不存在");
        }
        return version;
    }

    /**
     * 构造扫描目标信息。
     *
     * @param review 审核记录
     * @return 扫描目标信息
     */
    private ReviewTarget buildTarget(MarketReviewRecords review) {
        MarketAssets asset = assetsService.getById(review.getAssetId());
        MarketAssetVersions version = requireVersion(review.getVersionId());
        if (asset == null) {
            throw new BizException(CommonErrorCode.NOT_FOUND, "资产不存在");
        }
        return new ReviewTarget(asset.getAssetId(), version.getVersionId(), version.getVersion(),
                version.getFilePath(), asset.getAssetType());
    }

    /**
     * 加载审核流程的启用节点并按排序号升序返回。
     *
     * @param review 审核记录
     * @return 启用节点列表
     */
    private List<MarketReviewFlows> loadActiveNodes(MarketReviewRecords review) {
        if (review.getFlowId() == null) {
            return List.of();
        }
        return listSortedFlowNodes(review.getFlowId()).stream()
                .filter(node -> Integer.valueOf(1).equals(node.getEnabled()))
                .toList();
    }

    /**
     * 查询流程节点并按排序号、ID 升序排序。
     *
     * @param flowId 流程 ID
     * @return 排序后的节点列表
     */
    private List<MarketReviewFlows> listSortedFlowNodes(String flowId) {
        return listFlowNodes(flowId).stream()
                .sorted(Comparator.comparing(MarketReviewFlows::getSortNo,
                                Comparator.nullsLast(Integer::compareTo))
                        .thenComparing(MarketReviewFlows::getFlowStepId, Comparator.nullsLast(String::compareTo)))
                .toList();
    }

    /**
     * 根据扫描记录定位对应的流程节点；内置扫描（endpoint_id 为空）返回 null，失败按阻塞处理。
     *
     * @param nodes 流程节点列表
     * @param scan  扫描记录
     * @return 对应流程节点，内置扫描或找不到返回 null
     */
    private MarketReviewFlows resolveNode(List<MarketReviewFlows> nodes, MarketAssetScans scan) {
        if (scan.getEndpointId() == null) {
            return null;
        }
        return nodes.stream()
                .filter(node -> Objects.equals(node.getEndpointId(), scan.getEndpointId()))
                .findFirst()
                .orElse(null);
    }

    /**
     * 判断扫描节点失败是否阻塞审核流程，节点缺失时按阻塞处理。
     *
     * @param node 流程节点
     * @return 阻塞返回 true
     */
    private boolean isBlocking(MarketReviewFlows node) {
        return node == null || !Integer.valueOf(0).equals(node.getBlockOnFail());
    }

    /**
     * 校验字符串非空并返回去除首尾空白后的结果。
     *
     * @param value   原始值
     * @param message 校验失败提示
     * @return 去空白后的值
     */
    private String requireText(String value, String message) {
        if (value == null || value.isBlank()) {
            throw new BizException(CommonErrorCode.PARAM_INVALID, message);
        }
        return value.trim();
    }

    /**
     * 空白字符串转为 null。
     *
     * @param value 原始值
     * @return 去空白后的值或 null
     */
    private String trimToNull(String value) {
        if (value == null || value.isBlank()) {
            return null;
        }
        return value.trim();
    }

    /**
     * 截断超长文本。
     *
     * @param text      原始文本
     * @param maxLength 最大长度
     * @return 截断后的文本
     */
    private String truncate(String text, int maxLength) {
        if (text == null) {
            return null;
        }
        return text.length() <= maxLength ? text : text.substring(0, maxLength) + "...";
    }

    /**
     * 判断版本是否存在进行中的审核（扫描中或待审核）。
     *
     * @param versionId 版本 ID
     * @return 存在返回 true
     */
    private boolean hasActiveReview(String versionId) {
        return reviewRecordsService.count(new LambdaQueryWrapper<MarketReviewRecords>()
                .eq(MarketReviewRecords::getVersionId, versionId)
                .in(MarketReviewRecords::getStatus,
                        ReviewStatus.SCANNING.getCode(), ReviewStatus.PENDING.getCode())) > 0;
    }

    /**
     * 查询流程节点列表。
     *
     * @param flowId 流程 ID
     * @return 流程节点列表
     */
    private List<MarketReviewFlows> listFlowNodes(String flowId) {
        return reviewFlowsService.list(new LambdaQueryWrapper<MarketReviewFlows>()
                .eq(MarketReviewFlows::getFlowId, flowId)
                .orderByAsc(MarketReviewFlows::getSortNo)
                .orderByAsc(MarketReviewFlows::getFlowStepId));
    }

    /**
     * 查询某次审核的扫描记录列表。
     *
     * @param reviewId 审核记录 ID
     * @return 扫描记录列表
     */
    private List<MarketAssetScans> listScans(String reviewId) {
        List<MarketAssetScans> scans = new ArrayList<>(assetScansService.list(
                new LambdaQueryWrapper<MarketAssetScans>()
                        .eq(MarketAssetScans::getRunId, reviewId)));
        scans.sort(Comparator
                .comparing((MarketAssetScans scan) -> scan.getEndpointId() == null ? 0 : 1)
                .thenComparing(MarketAssetScans::getCreateTime,
                        Comparator.nullsLast(Comparator.naturalOrder()))
                .thenComparing(MarketAssetScans::getScanId,
                        Comparator.nullsLast(Comparator.naturalOrder())));
        return scans;
    }

    /**
     * 更新审核记录状态与审核结论字段。
     *
     * @param review 审核记录
     */
    private void updateReview(MarketReviewRecords review) {
        reviewRecordsService.update(new LambdaUpdateWrapper<MarketReviewRecords>()
                .eq(MarketReviewRecords::getReviewRecordId, review.getReviewRecordId())
                .set(MarketReviewRecords::getStatus, review.getStatus())
                .set(MarketReviewRecords::getReviewerId, review.getReviewerId())
                .set(MarketReviewRecords::getRejectReason, review.getRejectReason())
                .set(MarketReviewRecords::getReviewedAt, review.getReviewedAt())
                .set(MarketReviewRecords::getUpdateBy, review.getUpdateBy())
                .set(MarketReviewRecords::getUpdateTime, review.getUpdateTime()));
    }

    /**
     * 更新扫描记录状态与结果字段，显式写入 null 以清理旧值。
     *
     * @param scan 扫描记录
     */
    private void updateScan(MarketAssetScans scan) {
        assetScansService.update(new LambdaUpdateWrapper<MarketAssetScans>()
                .eq(MarketAssetScans::getScanId, scan.getScanId())
                .set(MarketAssetScans::getStatus, scan.getStatus())
                .set(MarketAssetScans::getVerdict, scan.getVerdict())
                .set(MarketAssetScans::getError, scan.getError())
                .set(MarketAssetScans::getStartedAt, scan.getStartedAt())
                .set(MarketAssetScans::getFinishedAt, scan.getFinishedAt()));
    }

    /**
     * 更新审核记录与版本审核状态。
     *
     * @param review  审核记录
     * @param version 版本
     */
    private void updateReviewAndVersion(MarketReviewRecords review, MarketAssetVersions version) {
        updateReview(review);
        versionsService.update(new LambdaUpdateWrapper<MarketAssetVersions>()
                .eq(MarketAssetVersions::getVersionId, version.getVersionId())
                .set(MarketAssetVersions::getModerationStatus, version.getModerationStatus())
                .set(MarketAssetVersions::getPublishResult, version.getPublishResult())
                .set(MarketAssetVersions::getReviewRecordId, version.getReviewRecordId())
                .set(MarketAssetVersions::getUpdateBy, version.getUpdateBy())
                .set(MarketAssetVersions::getUpdateTime, version.getUpdateTime()));
    }

    /**
     * 获取当前北京时间。
     *
     * @return 当前时间
     */
    private LocalDateTime now() {
        return LocalDateTime.now(TimeConstants.ZONE);
    }
}
