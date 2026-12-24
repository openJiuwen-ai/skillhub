package com.openjiuwen.marketplace.publication;

import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import com.openjiuwen.marketplace.entity.*;
import com.openjiuwen.marketplace.service.*;
import com.openjiuwen.common.enums.*;
import com.openjiuwen.common.error.*;
import com.openjiuwen.common.id.UlidGenerator;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import java.net.URI;
import java.time.LocalDateTime;
import java.util.*;

/** 持久化送审登记与待扫描任务，上传事务提交后由事件监听器派发执行，不在登记时伪造扫描成功。 */
@Service
@RequiredArgsConstructor
public class ReviewSubmissionService {
    private final MarketReviewFlowsService flows;
    private final MarketScanEndpointsService endpoints;
    private final MarketReviewRecordsService reviews;
    private final MarketAssetScansService scans;

    /** 上传前及事务内检查可选流程，停用或无效流程不得静默退化为其他流程。 */
    public ReviewPlan prepare(String flowId) {
        if (flowId == null) return new ReviewPlan(null, null, List.of());
        var steps = flows.list(Wrappers.<MarketReviewFlows>lambdaQuery().eq(MarketReviewFlows::getFlowId, flowId)
                .orderByAsc(MarketReviewFlows::getSortNo, MarketReviewFlows::getFlowStepId));
        if (steps.isEmpty() || steps.size() > 100) throw new BizException(CommonErrorCode.PARAM_INVALID, "审核流程不存在或节点数量不合法");
        Set<Integer> orders = new HashSet<>();
        for (var step : steps) {
            if (!Integer.valueOf(1).equals(step.getEnabled()) || step.getSortNo() == null || step.getSortNo() < 1
                    || !orders.add(step.getSortNo()) || !Set.of(0, 1).contains(Objects.requireNonNullElse(step.getBlockOnFail(), -1))
                    || !Objects.equals(step.getFlowName(), steps.get(0).getFlowName())) {
                throw new BizException(CommonErrorCode.PARAM_INVALID, "审核流程已停用或节点配置不合法");
            }
            var endpoint = step.getEndpointId() == null ? null : endpoints.getById(step.getEndpointId());
            if (endpoint == null || !Integer.valueOf(1).equals(endpoint.getEnabled()) || !https(endpoint.getUrl())) {
                throw new BizException(CommonErrorCode.PARAM_INVALID, "扫描服务不存在、停用或地址不合法");
            }
        }
        return new ReviewPlan(flowId, steps.get(0).getFlowName(), steps);
    }

    /** 与资产/版本/文件一起写入同一事务，固定内置扫描不得被未配置flow或外部开关跳过。 */
    public void enqueue(String reviewId, String assetId, String versionId, String publisherId, ReviewPlan plan, LocalDateTime now) {
        saved(reviews.save(MarketReviewRecords.builder().reviewRecordId(reviewId).assetId(assetId).versionId(versionId)
                .flowId(plan.flowId()).flowName(plan.flowName()).status(ReviewStatus.SCANNING.getCode())
                .createdBy(publisherId).createTime(now).updateTime(now).build()));
        // 与送审事件同事务登记；提交后派发已有reviewId，投递失败继续由扫描补偿任务恢复。
        saved(scans.save(task(assetId, versionId, reviewId, null, "待执行固定内置扫描；上传静态校验已完成", now)));
        for (var step : plan.steps()) {
            saved(scans.save(task(assetId, versionId, reviewId, step.getEndpointId(), "待固定内置扫描完成后按流程顺序执行", now)));
        }
    }

    /** 尚未执行的任务不填写虚假的开始/结束时间或done状态。 */
    private MarketAssetScans task(String assetId, String versionId, String runId, String endpoint, String verdict, LocalDateTime now) {
        return MarketAssetScans.builder().scanId(UlidGenerator.next()).assetId(assetId).versionId(versionId).runId(runId)
                .endpointId(endpoint).status(ScanStatus.PENDING.getCode()).verdict(verdict).createTime(now).build();
    }

    /** 只检查配置结构，当前登记阶段不调用外部扫描API。 */
    private boolean https(String value) {
        try { var uri = URI.create(value); return "https".equalsIgnoreCase(uri.getScheme()) && uri.getHost() != null
                && uri.getUserInfo() == null && uri.getFragment() == null; }
        catch (IllegalArgumentException | NullPointerException failure) { return false; }
    }

    /** 写入返回false时也必须触发事务回滚。 */
    private void saved(boolean value) {
        if (!value) throw new BizException(CommonErrorCode.INTERNAL_ERROR, "送审记录保存失败");
    }

    /** 本次送审所用流程信息，后续执行器负责串行及阻塞规则。 */
    public record ReviewPlan(String flowId, String flowName, List<MarketReviewFlows> steps) {
        /** 防止调用者增删步骤。 */
        public ReviewPlan { steps = List.copyOf(steps); }
    }
}
