package com.openjiuwen.marketplace.review.service.impl;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper;
import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import com.baomidou.mybatisplus.core.toolkit.IdWorker;
import com.openjiuwen.common.audit.AuditLogWriter;
import com.openjiuwen.common.constant.TimeConstants;
import com.openjiuwen.common.enums.AuditObjectType;
import com.openjiuwen.common.enums.AuditOperationType;
import com.openjiuwen.common.enums.AuditSource;
import com.openjiuwen.common.enums.AuditStatus;
import com.openjiuwen.common.enums.ReviewStatus;
import com.openjiuwen.common.error.BizException;
import com.openjiuwen.common.error.CommonErrorCode;
import com.openjiuwen.common.event.AuditEvent;
import com.openjiuwen.common.redis.RedisKeyConstants;
import com.openjiuwen.common.result.PageResult;
import com.openjiuwen.marketplace.entity.MarketReviewFlows;
import com.openjiuwen.marketplace.entity.MarketReviewRecords;
import com.openjiuwen.marketplace.entity.MarketScanEndpoints;
import com.openjiuwen.marketplace.service.MarketReviewFlowsService;
import com.openjiuwen.marketplace.service.MarketReviewRecordsService;
import com.openjiuwen.marketplace.service.MarketScanEndpointsService;
import com.openjiuwen.marketplace.review.model.internal.OperatorInfo;
import com.openjiuwen.marketplace.review.model.request.ScanEndpointDeleteRequest;
import com.openjiuwen.marketplace.review.engine.ScanEndpointUrlValidator;
import com.openjiuwen.marketplace.review.model.request.ScanEndpointSaveRequest;
import com.openjiuwen.marketplace.review.model.response.ScanEndpointView;
import com.openjiuwen.marketplace.review.service.ScanEndpointConfigService;
import com.openjiuwen.marketplace.review.support.ReviewOperationLockGuard;
import com.openjiuwen.marketplace.review.support.ScanHeaderProcessor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * 扫描服务接入配置服务实现。
 */
@Service
public class ScanEndpointConfigServiceImpl implements ScanEndpointConfigService {

    private final MarketScanEndpointsService scanEndpointsService;
    private final MarketReviewFlowsService reviewFlowsService;
    private final MarketReviewRecordsService reviewRecordsService;
    private final ScanHeaderProcessor headerProcessor;
    private final ScanEndpointUrlValidator endpointUrlValidator;
    private final ReviewOperationLockGuard operationLockGuard;
    private final AuditLogWriter auditLogWriter;

    /**
     * 构造扫描服务配置服务。
     *
     * @param scanEndpointsService 扫描服务配置服务
     * @param reviewFlowsService   审核流程节点服务
     * @param reviewRecordsService 审核记录服务
     * @param headerProcessor      请求头处理器
     * @param endpointUrlValidator 扫描服务地址校验器
     * @param operationLockGuard   审核写操作锁辅助组件
     * @param auditLogWriter       审计日志写入契约
     */
    public ScanEndpointConfigServiceImpl(MarketScanEndpointsService scanEndpointsService,
                                         MarketReviewFlowsService reviewFlowsService,
                                         MarketReviewRecordsService reviewRecordsService,
                                         ScanHeaderProcessor headerProcessor,
                                         ScanEndpointUrlValidator endpointUrlValidator,
                                         ReviewOperationLockGuard operationLockGuard,
                                         AuditLogWriter auditLogWriter) {
        this.scanEndpointsService = scanEndpointsService;
        this.reviewFlowsService = reviewFlowsService;
        this.reviewRecordsService = reviewRecordsService;
        this.headerProcessor = headerProcessor;
        this.endpointUrlValidator = endpointUrlValidator;
        this.operationLockGuard = operationLockGuard;
        this.auditLogWriter = auditLogWriter;
    }

    /**
     * 分页查询扫描服务列表，敏感请求头脱敏输出。
     *
     * @param pageNum  页码
     * @param pageSize 每页条数
     * @param name     服务名称模糊搜索关键字，可为空
     * @param method   请求方法筛选（GET / POST），可为空
     * @param enabled  启用状态筛选，可为空
     * @return 扫描服务分页结果
     */
    @Override
    public PageResult<ScanEndpointView> listEndpoints(long pageNum, long pageSize, String name,
                                                      String method, Boolean enabled) {
        long current = Math.max(pageNum, 1L);
        long size = Math.max(pageSize, 1L);
        LambdaQueryWrapper<MarketScanEndpoints> wrapper = new LambdaQueryWrapper<>();
        String keyword = trimToNull(name);
        if (keyword != null) {
            wrapper.like(MarketScanEndpoints::getName, keyword);
        }
        String methodFilter = trimToNull(method);
        if (methodFilter != null) {
            wrapper.eq(MarketScanEndpoints::getMethod, methodFilter.toUpperCase(Locale.ROOT));
        }
        if (enabled != null) {
            wrapper.eq(MarketScanEndpoints::getEnabled, enabled ? 1 : 0);
        }
        wrapper.orderByDesc(MarketScanEndpoints::getUpdateTime)
                .orderByDesc(MarketScanEndpoints::getEndpointId);
        Page<MarketScanEndpoints> page = scanEndpointsService.page(new Page<>(current, size), wrapper);
        List<ScanEndpointView> records = new ArrayList<>(page.getRecords().size());
        for (MarketScanEndpoints endpoint : page.getRecords()) {
            records.add(toView(endpoint));
        }
        return PageResult.of(records, page.getTotal(), current, size);
    }

    /**
     * 保存扫描服务：id 为空时新增，否则编辑。
     *
     * @param request  保存请求
     * @param operator 操作人
     * @return true 表示新增成功，false 表示修改成功
     */
    @Override
    @Transactional(rollbackFor = Exception.class)
    public boolean saveEndpoint(ScanEndpointSaveRequest request, OperatorInfo operator) {
        OperatorInfo actor = requireOperator(operator);
        String lockValue = operationLockGuard.lockOrThrow(RedisKeyConstants.LOCK_REVIEW_WRITE);
        try {
        if (request == null) {
            throw new BizException(CommonErrorCode.PARAM_INVALID, "请求参数不能为空");
        }
        String name = requireText(request.name(), "请输入扫描服务名称");
        if (name.length() > 128) {
            throw new BizException(CommonErrorCode.PARAM_INVALID, "服务名称不能超过 128 个字符");
        }
        String method = requireText(request.method(), "请选择请求方法").toUpperCase(Locale.ROOT);
        if (!"GET".equals(method) && !"POST".equals(method)) {
            throw new BizException(CommonErrorCode.PARAM_INVALID, "请求方法仅支持 GET 或 POST");
        }
        String url = requireText(request.url(), "请输入服务地址");
        validateUrl(url);
        if (request.timeoutSec() == null || request.timeoutSec() <= 0) {
            throw new BizException(CommonErrorCode.PARAM_INVALID, "超时时间必须大于 0 秒");
        }
        if (request.retryTimes() == null || request.retryTimes() < 0) {
            throw new BizException(CommonErrorCode.PARAM_INVALID, "重试次数不能为负数");
        }
        String id = trimToNull(request.endpointId());
        MarketScanEndpoints existing = null;
        if (id != null) {
            existing = scanEndpointsService.getById(id);
            if (existing == null) {
                throw new BizException(CommonErrorCode.NOT_FOUND, "记录不存在或已被删除，请刷新后重试");
            }
            assertNotUsedByActiveReview(id);
        }
        boolean enabled = request.enabled() == null || request.enabled();
        String headersJson = headerProcessor.normalizeHeaders(request.headersJson(),
                existing == null ? null : existing.getHeadersJson());
        String bodyTemplate = headerProcessor.normalizeBodyTemplate(request.bodyTemplate());
        LocalDateTime now = LocalDateTime.now(TimeConstants.ZONE);
        String operatorId = actor.userId();
        boolean created = existing == null;
        if (existing == null) {
            id = IdWorker.getIdStr();
            MarketScanEndpoints endpoint = MarketScanEndpoints.builder()
                    .endpointId(id)
                    .name(name)
                    .method(method)
                    .url(url)
                    .headersJson(headersJson)
                    .bodyTemplate(bodyTemplate)
                    .timeoutSec(request.timeoutSec())
                    .retryTimes(request.retryTimes())
                    .enabled(enabled ? 1 : 0)
                    .createdBy(operatorId)
                    .createTime(now)
                    .updateBy(operatorId)
                    .updateTime(now)
                    .build();
            scanEndpointsService.save(endpoint);
        } else {
            scanEndpointsService.update(new LambdaUpdateWrapper<MarketScanEndpoints>()
                    .eq(MarketScanEndpoints::getEndpointId, id)
                    .set(MarketScanEndpoints::getName, name)
                    .set(MarketScanEndpoints::getMethod, method)
                    .set(MarketScanEndpoints::getUrl, url)
                    .set(MarketScanEndpoints::getHeadersJson, headersJson)
                    .set(MarketScanEndpoints::getBodyTemplate, bodyTemplate)
                    .set(MarketScanEndpoints::getTimeoutSec, request.timeoutSec())
                    .set(MarketScanEndpoints::getRetryTimes, request.retryTimes())
                    .set(MarketScanEndpoints::getEnabled, enabled ? 1 : 0)
                    .set(MarketScanEndpoints::getUpdateBy, operatorId)
                    .set(MarketScanEndpoints::getUpdateTime, now));
        }
        auditLogWriter.write(buildAuditEvent(actor, AuditOperationType.SCAN_ENDPOINT_SAVE,
                id, name, now));
        return created;
        } finally {
            operationLockGuard.unlockAfterTransaction(RedisKeyConstants.LOCK_REVIEW_WRITE, lockValue);
        }
    }

    /**
     * 批量删除扫描服务，被审核流程节点引用时拒绝删除。
     *
     * @param request  删除请求
     * @param operator 操作人
     */
    @Override
    @Transactional(rollbackFor = Exception.class)
    public void deleteEndpoint(ScanEndpointDeleteRequest request, OperatorInfo operator) {
        OperatorInfo actor = requireOperator(operator);
        String lockValue = operationLockGuard.lockOrThrow(RedisKeyConstants.LOCK_REVIEW_WRITE);
        try {
        if (request == null) {
            throw new BizException(CommonErrorCode.PARAM_INVALID, "删除请求不能为空");
        }
        List<String> endpointIds = normalizeEndpointIds(request.endpointIds());
        Map<String, MarketScanEndpoints> existing = new LinkedHashMap<>();
        for (MarketScanEndpoints endpoint : scanEndpointsService.listByIds(endpointIds)) {
            existing.put(endpoint.getEndpointId(), endpoint);
        }
        if (existing.size() != endpointIds.size()) {
            throw new BizException(CommonErrorCode.NOT_FOUND, "部分扫描服务不存在或已被删除，请刷新后重试");
        }
        List<MarketReviewFlows> referenced = reviewFlowsService.list(new LambdaQueryWrapper<MarketReviewFlows>()
                .select(MarketReviewFlows::getEndpointId)
                .in(MarketReviewFlows::getEndpointId, endpointIds));
        Set<String> referencedIds = new LinkedHashSet<>();
        for (MarketReviewFlows node : referenced) {
            if (existing.containsKey(node.getEndpointId())) {
                referencedIds.add(node.getEndpointId());
            }
        }
        if (!referencedIds.isEmpty()) {
            List<String> referencedNames = referencedIds.stream()
                    .map(id -> existing.get(id).getName())
                    .toList();
            throw new BizException(CommonErrorCode.CONFLICT, "以下扫描服务仍被审核流程使用："
                    + String.join("、", referencedNames) + "，请先从流程中移除后再删除");
        }
        scanEndpointsService.removeByIds(endpointIds);
        LocalDateTime now = LocalDateTime.now(TimeConstants.ZONE);
        for (String endpointId : endpointIds) {
            MarketScanEndpoints endpoint = existing.get(endpointId);
            auditLogWriter.write(buildAuditEvent(actor, AuditOperationType.SCAN_ENDPOINT_DELETE,
                    endpointId, endpoint == null ? null : endpoint.getName(), now));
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

    /** 构造扫描服务配置审计事件，与业务事务共同提交或回滚。 */
    private AuditEvent buildAuditEvent(OperatorInfo operator, AuditOperationType operation,
                                       String objectId, String objectName, LocalDateTime now) {
        return AuditEvent.builder()
                .objectType(AuditObjectType.SCAN.getCode())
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
     * 校验扫描服务是否被扫描中或待审核的审核记录关联流程使用；存在时禁止修改。
     *
     * @param endpointId 扫描服务 ID
     */
    private void assertNotUsedByActiveReview(String endpointId) {
        List<MarketReviewFlows> nodes = reviewFlowsService.list(new LambdaQueryWrapper<MarketReviewFlows>()
                .select(MarketReviewFlows::getFlowId)
                .eq(MarketReviewFlows::getEndpointId, endpointId));
        if (nodes.isEmpty()) {
            return;
        }
        Set<String> flowIds = new LinkedHashSet<>();
        for (MarketReviewFlows node : nodes) {
            if (node.getFlowId() != null && !node.getFlowId().isBlank()) {
                flowIds.add(node.getFlowId());
            }
        }
        if (flowIds.isEmpty()) {
            return;
        }
        long count = reviewRecordsService.count(new LambdaQueryWrapper<MarketReviewRecords>()
                .in(MarketReviewRecords::getFlowId, flowIds)
                .in(MarketReviewRecords::getStatus,
                        ReviewStatus.SCANNING.getCode(), ReviewStatus.PENDING.getCode()));
        if (count > 0) {
            throw new BizException(CommonErrorCode.CONFLICT,
                    "该扫描服务被扫描中或待审核的审核流程使用，无法修改");
        }
    }

    /**
     * 校验服务地址：默认仅允许 HTTPS，开启 allow-http 后允许 HTTP/HTTPS。
     *
     * @param url 服务地址
     */
    private void validateUrl(String url) {
        try {
            endpointUrlValidator.validate(url);
        } catch (IllegalArgumentException ex) {
            throw new BizException(CommonErrorCode.PARAM_INVALID, ex.getMessage());
        }
    }

    /**
     * 构造扫描服务视图，敏感请求头脱敏输出。
     *
     * @param endpoint 扫描服务实体
     * @return 扫描服务视图
     */
    private ScanEndpointView toView(MarketScanEndpoints endpoint) {
        return new ScanEndpointView(
                endpoint.getEndpointId(),
                endpoint.getName(),
                endpoint.getMethod(),
                endpoint.getUrl(),
                headerProcessor.maskHeaders(endpoint.getHeadersJson()),
                endpoint.getBodyTemplate(),
                endpoint.getTimeoutSec() == null ? 0 : endpoint.getTimeoutSec(),
                endpoint.getRetryTimes() == null ? 0 : endpoint.getRetryTimes(),
                Integer.valueOf(1).equals(endpoint.getEnabled()),
                endpoint.getCreatedBy(),
                endpoint.getCreateTime(),
                endpoint.getUpdateBy(),
                endpoint.getUpdateTime());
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
     * 校验并规范化待删除扫描服务 ID 列表。
     *
     * @param endpointIds 原始扫描服务 ID 列表
     * @return 去重后的扫描服务 ID 列表
     */
    private List<String> normalizeEndpointIds(List<String> endpointIds) {
        if (endpointIds == null || endpointIds.isEmpty()) {
            throw new BizException(CommonErrorCode.PARAM_INVALID, "请选择要删除的扫描服务");
        }
        if (endpointIds.size() > 100) {
            throw new BizException(CommonErrorCode.PARAM_INVALID, "一次最多删除 100 个扫描服务");
        }
        Set<String> normalized = new LinkedHashSet<>();
        for (String endpointId : endpointIds) {
            normalized.add(requireText(endpointId, "扫描服务 ID 不能为空"));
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
