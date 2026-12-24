package com.openjiuwen.marketplace.review.service.impl;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper;
import com.baomidou.mybatisplus.core.metadata.IPage;
import com.baomidou.mybatisplus.core.toolkit.IdWorker;
import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import com.openjiuwen.common.audit.AuditLogWriter;
import com.openjiuwen.common.constant.TimeConstants;
import com.openjiuwen.common.enums.AuditObjectType;
import com.openjiuwen.common.enums.AuditOperationType;
import com.openjiuwen.common.enums.AuditSource;
import com.openjiuwen.common.enums.AuditStatus;
import com.openjiuwen.common.enums.ReviewStatus;
import com.openjiuwen.common.event.AuditEvent;
import com.openjiuwen.common.redis.RedisKeyConstants;
import com.openjiuwen.common.error.BizException;
import com.openjiuwen.common.error.CommonErrorCode;
import com.openjiuwen.common.result.PageResult;
import com.openjiuwen.marketplace.entity.MarketReviewFlows;
import com.openjiuwen.marketplace.entity.MarketReviewRecords;
import com.openjiuwen.marketplace.entity.MarketScanEndpoints;
import com.openjiuwen.marketplace.service.MarketReviewFlowsService;
import com.openjiuwen.marketplace.service.MarketReviewRecordsService;
import com.openjiuwen.marketplace.service.MarketScanEndpointsService;
import com.openjiuwen.marketplace.review.model.internal.OperatorInfo;
import com.openjiuwen.marketplace.review.model.request.ReviewFlowDeleteRequest;
import com.openjiuwen.marketplace.review.model.request.ReviewFlowNodeRequest;
import com.openjiuwen.marketplace.review.model.request.ReviewFlowSaveRequest;
import com.openjiuwen.marketplace.review.model.request.ReviewFlowToggleRequest;
import com.openjiuwen.marketplace.review.model.response.ReviewFlowView;
import com.openjiuwen.marketplace.review.service.ReviewFlowConfigService;
import com.openjiuwen.marketplace.review.support.ReviewOperationLockGuard;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * 审核流程模板配置服务实现。
 */
@Service
public class ReviewFlowConfigServiceImpl implements ReviewFlowConfigService {

    private final MarketReviewFlowsService reviewFlowsService;
    private final MarketScanEndpointsService scanEndpointsService;
    private final MarketReviewRecordsService reviewRecordsService;
    private final ReviewOperationLockGuard operationLockGuard;
    private final AuditLogWriter auditLogWriter;

    /**
     * 构造审核流程配置服务。
     *
     * @param reviewFlowsService   审核流程节点服务
     * @param scanEndpointsService 扫描服务配置服务
     * @param reviewRecordsService 审核记录服务
     * @param operationLockGuard   审核写操作锁辅助组件
     * @param auditLogWriter       审计日志写入契约
     */
    public ReviewFlowConfigServiceImpl(MarketReviewFlowsService reviewFlowsService,
                                       MarketScanEndpointsService scanEndpointsService,
                                       MarketReviewRecordsService reviewRecordsService,
                                       ReviewOperationLockGuard operationLockGuard,
                                       AuditLogWriter auditLogWriter) {
        this.reviewFlowsService = reviewFlowsService;
        this.scanEndpointsService = scanEndpointsService;
        this.reviewRecordsService = reviewRecordsService;
        this.operationLockGuard = operationLockGuard;
        this.auditLogWriter = auditLogWriter;
    }

    /**
     * 分页查询审核流程列表，按流程 ID 聚合节点。
     *
     * @param pageNum  页码
     * @param pageSize 每页条数
     * @param flowName 流程名称模糊搜索关键字，可为空
     * @param enabled  流程启用状态，可为空
     * @return 审核流程分页结果
     */
    @Override
    public PageResult<ReviewFlowView> listFlows(long pageNum, long pageSize, String flowName, Boolean enabled) {
        long current = Math.max(pageNum, 1L);
        long size = Math.max(pageSize, 1L);
        String keyword = trimToNull(flowName);
        Integer enabledValue = enabled == null ? null : (enabled ? 1 : 0);
        IPage<MarketReviewFlows> flowPage = reviewFlowsService.selectFlowPage(
                new Page<>(current, size), keyword, enabledValue);
        List<String> flowIds = flowPage.getRecords().stream()
                .map(MarketReviewFlows::getFlowId)
                .toList();
        if (flowIds.isEmpty()) {
            return PageResult.of(List.of(), flowPage.getTotal(), current, size);
        }
        List<MarketReviewFlows> rows = reviewFlowsService.list(new LambdaQueryWrapper<MarketReviewFlows>()
                .in(MarketReviewFlows::getFlowId, flowIds)
                .orderByAsc(MarketReviewFlows::getSortNo)
                .orderByAsc(MarketReviewFlows::getFlowStepId));
        Map<String, List<MarketReviewFlows>> grouped = new LinkedHashMap<>();
        for (String flowId : flowIds) {
            grouped.put(flowId, new ArrayList<>());
        }
        Set<String> endpointIds = new HashSet<>();
        for (MarketReviewFlows row : rows) {
            List<MarketReviewFlows> nodeRows = grouped.get(row.getFlowId());
            if (nodeRows != null) {
                nodeRows.add(row);
            }
            if (row.getEndpointId() != null) {
                endpointIds.add(row.getEndpointId());
            }
        }
        Map<String, MarketScanEndpoints> endpoints = new HashMap<>();
        if (!endpointIds.isEmpty()) {
            for (MarketScanEndpoints endpoint : scanEndpointsService.listByIds(endpointIds)) {
                endpoints.put(endpoint.getEndpointId(), endpoint);
            }
        }
        List<ReviewFlowView> records = new ArrayList<>(flowIds.size());
        for (String flowId : flowIds) {
            List<MarketReviewFlows> nodeRows = grouped.get(flowId);
            if (nodeRows != null && !nodeRows.isEmpty()) {
                records.add(buildFlowView(flowId, nodeRows, endpoints));
            }
        }
        return PageResult.of(records, flowPage.getTotal(), current, size);
    }

    /**
     * 保存审核流程：flowId 为空时新增，否则替换该流程全部节点。
     *
     * @param request  保存请求
     * @param operator 操作人
     * @return true 表示新增成功，false 表示修改成功
     */
    @Override
    @Transactional(rollbackFor = Exception.class)
    public boolean saveFlow(ReviewFlowSaveRequest request, OperatorInfo operator) {
        OperatorInfo actor = requireOperator(operator);
        String lockValue = operationLockGuard.lockOrThrow(RedisKeyConstants.LOCK_REVIEW_WRITE);
        try {
        if (request == null) {
            throw new BizException(CommonErrorCode.PARAM_INVALID, "保存请求不能为空");
        }
        String flowName = requireText(request.flowName(), "请输入流程名称");
        if (flowName.length() > 128) {
            throw new BizException(CommonErrorCode.PARAM_INVALID, "流程名称不能超过 128 个字符");
        }
        if (request.nodes() == null || request.nodes().isEmpty()) {
            throw new BizException(CommonErrorCode.PARAM_INVALID, "请至少添加一个流程节点");
        }
        String flowId = trimToNull(request.flowId());
        boolean created = flowId == null;
        List<MarketReviewFlows> existingRows = List.of();
        if (flowId != null) {
            existingRows = listFlowRows(flowId);
            if (existingRows.isEmpty()) {
                throw new BizException(CommonErrorCode.NOT_FOUND, "审核流程不存在或已被删除，请刷新后重试");
            }
            assertNoActiveReview(flowId, "修改");
        } else {
            flowId = IdWorker.getIdStr();
        }
        Set<Integer> sortNos = new HashSet<>();
        Set<String> endpointIds = new HashSet<>();
        List<MarketReviewFlows> newRows = new ArrayList<>(request.nodes().size());
        LocalDateTime now = LocalDateTime.now(TimeConstants.ZONE);
        String operatorId = actor.userId();
        String createdBy = operatorId;
        LocalDateTime createTime = now;
        if (!existingRows.isEmpty()) {
            createdBy = existingRows.get(0).getCreatedBy();
            createTime = existingRows.get(0).getCreateTime() == null ? now : existingRows.get(0).getCreateTime();
        }
        for (ReviewFlowNodeRequest node : request.nodes()) {
            if (node == null) {
                throw new BizException(CommonErrorCode.PARAM_INVALID, "请至少添加一个流程节点");
            }
            String endpointId = requireText(node.endpointId(), "请选择扫描服务");
            if (node.sortNo() == null || node.sortNo() < 1) {
                throw new BizException(CommonErrorCode.PARAM_INVALID, "节点顺序号必须大于 0");
            }
            if (node.enabled() == null || node.blockOnFail() == null) {
                throw new BizException(CommonErrorCode.PARAM_INVALID, "请设置节点启用状态和失败阻塞策略");
            }
            if (!sortNos.add(node.sortNo())) {
                throw new BizException(CommonErrorCode.PARAM_INVALID, "节点顺序号不能重复，请检查节点顺序");
            }
            if (!endpointIds.add(endpointId)) {
                throw new BizException(CommonErrorCode.PARAM_INVALID, "同一流程中不能重复配置同一个扫描服务");
            }
            MarketScanEndpoints endpoint = scanEndpointsService.getById(endpointId);
            if (endpoint == null) {
                throw new BizException(CommonErrorCode.BUSINESS_ERROR, "所选扫描服务不存在，请刷新后重试");
            }
            newRows.add(MarketReviewFlows.builder()
                    .flowStepId(IdWorker.getIdStr())
                    .flowId(flowId)
                    .flowName(flowName)
                    .endpointId(endpointId)
                    .sortNo(node.sortNo())
                    .enabled(node.enabled() ? 1 : 0)
                    .blockOnFail(node.blockOnFail() ? 1 : 0)
                    .createdBy(createdBy)
                    .createTime(createTime)
                    .updateBy(operatorId)
                    .updateTime(now)
                    .build());
        }
        if (!existingRows.isEmpty()) {
            reviewFlowsService.remove(new LambdaQueryWrapper<MarketReviewFlows>()
                    .eq(MarketReviewFlows::getFlowId, flowId));
        }
        reviewFlowsService.saveBatch(newRows);
        auditLogWriter.write(buildAuditEvent(actor, AuditOperationType.REVIEW_FLOW_SAVE,
                flowId, flowName, now));
        return created;
        } finally {
            operationLockGuard.unlockAfterTransaction(RedisKeyConstants.LOCK_REVIEW_WRITE, lockValue);
        }
    }

    /**
     * 切换整条审核流程的启用状态。
     *
     * @param request  启停请求
     * @param operator 操作人
     */
    @Override
    @Transactional(rollbackFor = Exception.class)
    public void toggleFlow(ReviewFlowToggleRequest request, OperatorInfo operator) {
        OperatorInfo actor = requireOperator(operator);
        String lockValue = operationLockGuard.lockOrThrow(RedisKeyConstants.LOCK_REVIEW_WRITE);
        try {
        if (request == null) {
            throw new BizException(CommonErrorCode.PARAM_INVALID, "启停请求不能为空");
        }
        String flowId = requireText(request.flowId(), "请选择审核流程");
        if (request.enabled() == null) {
            throw new BizException(CommonErrorCode.PARAM_INVALID, "请选择启用或停用");
        }
        List<MarketReviewFlows> rows = listFlowRows(flowId);
        if (rows.isEmpty()) {
            throw new BizException(CommonErrorCode.NOT_FOUND, "审核流程不存在或已被删除，请刷新后重试");
        }
        assertNoActiveReview(flowId, "启用或停用");
        LocalDateTime now = LocalDateTime.now(TimeConstants.ZONE);
        reviewFlowsService.update(new LambdaUpdateWrapper<MarketReviewFlows>()
                .eq(MarketReviewFlows::getFlowId, flowId)
                .set(MarketReviewFlows::getEnabled, request.enabled() ? 1 : 0)
                .set(MarketReviewFlows::getUpdateBy, actor.userId())
                .set(MarketReviewFlows::getUpdateTime, now));
        auditLogWriter.write(buildAuditEvent(actor, AuditOperationType.REVIEW_FLOW_TOGGLE,
                flowId, rows.get(0).getFlowName(), now));
        } finally {
            operationLockGuard.unlockAfterTransaction(RedisKeyConstants.LOCK_REVIEW_WRITE, lockValue);
        }
    }

    /**
     * 批量删除审核流程，存在审核中或待审核审核记录时拒绝删除。
     *
     * @param request  删除请求
     * @param operator 操作人
     */
    @Override
    @Transactional(rollbackFor = Exception.class)
    public void deleteFlow(ReviewFlowDeleteRequest request, OperatorInfo operator) {
        OperatorInfo actor = requireOperator(operator);
        String lockValue = operationLockGuard.lockOrThrow(RedisKeyConstants.LOCK_REVIEW_WRITE);
        try {
        if (request == null) {
            throw new BizException(CommonErrorCode.PARAM_INVALID, "请求参数不能为空");
        }
        List<String> flowIds = normalizeFlowIds(request.flowIds());
        List<MarketReviewFlows> rows = reviewFlowsService.list(new LambdaQueryWrapper<MarketReviewFlows>()
                .in(MarketReviewFlows::getFlowId, flowIds));
        Map<String, String> flowNames = new LinkedHashMap<>();
        for (MarketReviewFlows row : rows) {
            flowNames.putIfAbsent(row.getFlowId(), row.getFlowName());
        }
        if (flowNames.size() != flowIds.size()) {
            throw new BizException(CommonErrorCode.NOT_FOUND, "部分审核流程不存在或已被删除，请刷新后重试");
        }
        List<MarketReviewRecords> referenced = reviewRecordsService.list(new LambdaQueryWrapper<MarketReviewRecords>()
                .select(MarketReviewRecords::getFlowId)
                .in(MarketReviewRecords::getFlowId, flowIds)
                .in(MarketReviewRecords::getStatus,
                        ReviewStatus.SCANNING.getCode(), ReviewStatus.PENDING.getCode()));
        Set<String> referencedIds = new LinkedHashSet<>();
        for (MarketReviewRecords record : referenced) {
            if (flowNames.containsKey(record.getFlowId())) {
                referencedIds.add(record.getFlowId());
            }
        }
        if (!referencedIds.isEmpty()) {
            List<String> referencedNames = referencedIds.stream().map(flowNames::get).toList();
            throw new BizException(CommonErrorCode.CONFLICT, "以下审核流程仍有审核中或待审核的审核记录，无法删除："
                    + String.join("、", referencedNames) + "；如需停止使用请先停用");
        }
        reviewFlowsService.remove(new LambdaQueryWrapper<MarketReviewFlows>()
                .in(MarketReviewFlows::getFlowId, flowIds));
        LocalDateTime now = LocalDateTime.now(TimeConstants.ZONE);
        for (String flowId : flowIds) {
            auditLogWriter.write(buildAuditEvent(actor, AuditOperationType.REVIEW_FLOW_DELETE,
                    flowId, flowNames.get(flowId), now));
        }
        } finally {
            operationLockGuard.unlockAfterTransaction(RedisKeyConstants.LOCK_REVIEW_WRITE, lockValue);
        }
    }

    /** 配置写操作必须来自真实登录用户，禁止匿名或群组密钥写入空操作人。 */
    private OperatorInfo requireOperator(OperatorInfo operator) {
        if (operator == null || operator.userId() == null || operator.userId().isBlank()) {
            throw new BizException(CommonErrorCode.UNAUTHORIZED);
        }
        return operator;
    }

    /** 构造配置变更审计事件，与业务事务共同提交或回滚。 */
    private AuditEvent buildAuditEvent(OperatorInfo operator, AuditOperationType operation,
                                       String objectId, String objectName, LocalDateTime now) {
        return AuditEvent.builder()
                .objectType(AuditObjectType.CONFIG.getCode())
                .objectId(objectId)
                .objectName(objectName)
                .operationType(operation.getCode())
                .status(AuditStatus.SUCCESS.getCode())
                .operatorId(operator.userId())
                .operatorName(operator.userName() == null || operator.userName().isBlank()
                        ? operator.userId() : operator.userName())
                .source(AuditSource.API.getCode())
                .createTime(now)
                .build();
    }

    /**
     * 校验流程是否存在扫描中或待审核的审核记录；存在时禁止修改流程或启停。
     *
     * @param flowId 流程 ID
     * @param action 操作名称
     */
    private void assertNoActiveReview(String flowId, String action) {
        long count = reviewRecordsService.count(new LambdaQueryWrapper<MarketReviewRecords>()
                .eq(MarketReviewRecords::getFlowId, flowId)
                .in(MarketReviewRecords::getStatus,
                        ReviewStatus.SCANNING.getCode(), ReviewStatus.PENDING.getCode()));
        if (count > 0) {
            throw new BizException(CommonErrorCode.CONFLICT,
                    "该审核流程仍有扫描中或待审核的审核记录，无法" + action);
        }
    }

    /**
     * 查询流程节点行，按排序号升序返回。
     *
     * @param flowId 流程 ID
     * @return 流程节点列表
     */
    private List<MarketReviewFlows> listFlowRows(String flowId) {
        return reviewFlowsService.list(new LambdaQueryWrapper<MarketReviewFlows>()
                .eq(MarketReviewFlows::getFlowId, flowId)
                .orderByAsc(MarketReviewFlows::getSortNo)
                .orderByAsc(MarketReviewFlows::getFlowStepId));
    }

    /**
     * 构造审核流程视图。
     *
     * @param flowId        流程 ID
     * @param rows          流程节点行
     * @param endpoints 扫描服务映射
     * @return 审核流程视图
     */
    private ReviewFlowView buildFlowView(String flowId, List<MarketReviewFlows> rows,
                                         Map<String, MarketScanEndpoints> endpoints) {
        List<MarketReviewFlows> sorted = rows.stream()
                .sorted(Comparator.comparing(MarketReviewFlows::getSortNo,
                                Comparator.nullsLast(Integer::compareTo))
                        .thenComparing(MarketReviewFlows::getFlowStepId, Comparator.nullsLast(String::compareTo)))
                .toList();
        List<ReviewFlowView.Node> nodes = sorted.stream()
                .map(row -> {
                    MarketScanEndpoints endpoint = endpoints.get(row.getEndpointId());
                    return new ReviewFlowView.Node(
                            row.getFlowStepId(),
                            row.getEndpointId(),
                            endpoint == null ? null : endpoint.getName(),
                            endpoint == null ? null : endpoint.getUrl(),
                            row.getSortNo() == null ? 0 : row.getSortNo(),
                            Integer.valueOf(1).equals(row.getEnabled()),
                            !Integer.valueOf(0).equals(row.getBlockOnFail()));
                })
                .toList();
        boolean enabled = nodes.stream().anyMatch(ReviewFlowView.Node::enabled);
        MarketReviewFlows first = sorted.isEmpty() ? null : sorted.get(0);
        return new ReviewFlowView(
                flowId,
                first == null ? null : first.getFlowName(),
                enabled,
                nodes,
                first == null ? null : first.getCreatedBy(),
                first == null ? null : first.getCreateTime(),
                first == null ? null : first.getUpdateBy(),
                first == null ? null : first.getUpdateTime());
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
     * 校验并规范化待删除流程 ID 列表。
     *
     * @param flowIds 原始流程 ID 列表
     * @return 去重后的流程 ID 列表
     */
    private List<String> normalizeFlowIds(List<String> flowIds) {
        if (flowIds == null || flowIds.isEmpty()) {
            throw new BizException(CommonErrorCode.PARAM_INVALID, "请选择要删除的审核流程");
        }
        if (flowIds.size() > 100) {
            throw new BizException(CommonErrorCode.PARAM_INVALID, "一次最多删除 100 个审核流程");
        }
        Set<String> normalized = new LinkedHashSet<>();
        for (String flowId : flowIds) {
            normalized.add(requireText(flowId, "审核流程 ID 不能为空"));
        }
        return new ArrayList<>(normalized);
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
}
