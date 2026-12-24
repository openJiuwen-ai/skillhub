package com.openjiuwen.governance.service;

import com.baomidou.mybatisplus.core.conditions.query.QueryWrapper;
import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import com.openjiuwen.common.constant.PaginationConstants;
import com.openjiuwen.common.enums.AuditObjectType;
import com.openjiuwen.common.enums.AuditSource;
import com.openjiuwen.common.enums.AuditStatus;
import com.openjiuwen.common.enums.StringCodeEnums;
import com.openjiuwen.common.error.BizException;
import com.openjiuwen.common.error.CommonErrorCode;
import com.openjiuwen.common.result.PageResult;
import com.openjiuwen.governance.dto.AuditLogDetailResponse;
import com.openjiuwen.governance.dto.AuditLogListItemResponse;
import com.openjiuwen.governance.dto.AuditLogQueryRequest;
import com.openjiuwen.governance.entity.AuditLogs;
import org.springframework.stereotype.Service;
import org.springframework.util.StringUtils;

import java.time.Duration;
import java.time.LocalDateTime;
import java.util.Collections;
import java.util.List;
import java.util.Locale;

/**
 * 审计日志查询服务。
 *
 * <p>只读查询 {@code audit_logs}；列表支持对象、操作、状态、操作人、来源、关键词与时间筛选，
 * 时间范围最长 90 天。详情按 auditId 返回完整审计记录。
 */
@Service
public class AuditQueryService {

    /** 审计查询最大时间跨度（天） */
    private static final int MAX_RANGE_DAYS = 90;

    /** 关键词最大长度 */
    private static final int MAX_KEYWORD_LENGTH = 128;

    /** 操作类型最大长度 */
    private static final int MAX_OPERATION_TYPE_LENGTH = 32;

    private final AuditLogsService auditLogsService;

    /**
     * 构造审计查询服务。
     *
     * @param auditLogsService 审计日志表级服务
     */
    public AuditQueryService(AuditLogsService auditLogsService) {
        this.auditLogsService = auditLogsService;
    }

    /**
     * 分页查询审计日志。
     *
     * @param request 查询参数
     * @return 审计日志分页结果
     */
    public PageResult<AuditLogListItemResponse> list(AuditLogQueryRequest request) {
        AuditLogQueryRequest query = request == null ? new AuditLogQueryRequest() : request;
        String objectType = resolveObjectType(query.resolveObjectType());
        String objectId = trimToNull(query.resolveObjectId());
        String operationType = resolveOperationType(query.resolveOperationType());
        String status = resolveStatus(query.resolveStatus());
        String operatorId = trimToNull(query.resolveOperatorId());
        String operatorName = trimToNull(query.resolveOperatorName());
        String operator = trimToNull(query.resolveOperator());
        String source = resolveSource(query.resolveSource());
        String keyword = trimToNull(query.getKeyword());
        LocalDateTime from = TimeRangeParser.parseDateTime(query.resolveFrom(), false);
        LocalDateTime to = TimeRangeParser.parseDateTime(query.resolveTo(), true);
        validateRange(from, to);
        validateLength(keyword, MAX_KEYWORD_LENGTH, "keyword");
        validateLength(objectId, 50, "objectId");
        validateLength(operatorId, 50, "operatorId");
        validateLength(operatorName, 128, "operatorName");

        long pageNum = PaginationConstants.normalizePageNum(query.resolvePageNum());
        long pageSize = PaginationConstants.normalizePageSize(query.resolvePageSize());

        QueryWrapper<AuditLogs> wrapper = new QueryWrapper<>();
        if (objectType != null) {
            wrapper.eq("object_type", objectType);
        }
        if (objectId != null) {
            wrapper.eq("object_id", objectId);
        }
        if (operationType != null) {
            wrapper.eq("operation_type", operationType);
        }
        if (status != null) {
            wrapper.eq("status", status);
        }
        if (operatorId != null) {
            wrapper.eq("operator_id", operatorId);
        }
        if (operatorName != null) {
            wrapper.like("operator_name", operatorName);
        }
        if (source != null) {
            wrapper.eq("source", source);
        }
        if (from != null) {
            wrapper.ge("create_time", from);
        }
        if (to != null) {
            wrapper.le("create_time", to);
        }
        if (keyword != null) {
            wrapper.and(w -> w.like("object_name", keyword)
                    .or().like("object_package", keyword)
                    .or().like("object_id", keyword)
                    .or().like("operator_name", keyword)
                    .or().like("operator_id", keyword));
        }
        if (operator != null && operatorId == null && operatorName == null) {
            wrapper.and(w -> w.eq("operator_id", operator).or().like("operator_name", operator));
        }
        wrapper.orderByDesc("create_time").orderByDesc("audit_id");

        Page<AuditLogs> page = new Page<>(pageNum, pageSize);
        Page<AuditLogs> result = auditLogsService.page(page, wrapper);
        if (result == null) {
            return PageResult.empty(pageNum, pageSize);
        }
        List<AuditLogs> logs = result.getRecords();
        List<AuditLogListItemResponse> records = logs == null || logs.isEmpty()
                ? Collections.emptyList()
                : logs.stream().map(this::toListItem).toList();
        return PageResult.of(records, result.getTotal(), pageNum, pageSize);
    }

    /**
     * 查询审计日志详情。
     *
     * @param auditId 审计日志 ID
     * @return 审计详情
     */
    public AuditLogDetailResponse detail(String auditId) {
        if (!StringUtils.hasText(auditId)) {
            throw new BizException(CommonErrorCode.PARAM_INVALID, "auditId 不能为空");
        }
        AuditLogs log = auditLogsService.getById(auditId.trim());
        if (log == null) {
            throw new BizException(CommonErrorCode.NOT_FOUND, "审计日志不存在");
        }
        return AuditLogDetailResponse.builder()
                .auditId(log.getAuditId())
                .objectType(log.getObjectType())
                .objectId(log.getObjectId())
                .objectName(log.getObjectName())
                .objectPackage(log.getObjectPackage())
                .objectVersion(log.getObjectVersion())
                .operationType(log.getOperationType())
                .status(log.getStatus())
                .operatorId(log.getOperatorId())
                .operatorName(log.getOperatorName())
                .source(log.getSource())
                .durationMs(log.getDurationMs())
                .createTime(log.getCreateTime())
                .build();
    }

    /**
     * 解析对象类型。
     *
     * @param raw 原始值
     * @return 对象类型编码；为空返回 null
     */
    private String resolveObjectType(String raw) {
        if (!StringUtils.hasText(raw)) {
            return null;
        }
        AuditObjectType type = StringCodeEnums.fromCodeOrNull(AuditObjectType.class,
                raw.trim().toLowerCase(Locale.ROOT));
        if (type == null) {
            throw new BizException(CommonErrorCode.PARAM_INVALID,
                    "objectType 仅支持 asset、group、user、config、scan、review");
        }
        return type.getCode();
    }

    /**
     * 解析操作类型。
     *
     * @param raw 原始值
     * @return 操作类型；为空返回 null
     */
    private String resolveOperationType(String raw) {
        String value = trimToNull(raw);
        if (value == null) {
            return null;
        }
        if (value.length() > MAX_OPERATION_TYPE_LENGTH) {
            throw new BizException(CommonErrorCode.PARAM_INVALID, "operationType 长度不能超过 32");
        }
        return value.toLowerCase(Locale.ROOT);
    }

    /**
     * 解析操作状态。
     *
     * @param raw 原始值
     * @return 状态编码；为空返回 null
     */
    private String resolveStatus(String raw) {
        if (!StringUtils.hasText(raw)) {
            return null;
        }
        AuditStatus status = StringCodeEnums.fromCodeOrNull(AuditStatus.class,
                raw.trim().toLowerCase(Locale.ROOT));
        if (status == null) {
            throw new BizException(CommonErrorCode.PARAM_INVALID, "status 仅支持 success 或 failed");
        }
        return status.getCode();
    }

    /**
     * 解析来源。
     *
     * @param raw 原始值
     * @return 来源编码；为空返回 null
     */
    private String resolveSource(String raw) {
        if (!StringUtils.hasText(raw)) {
            return null;
        }
        AuditSource source = StringCodeEnums.fromCodeOrNull(AuditSource.class,
                raw.trim().toLowerCase(Locale.ROOT));
        if (source == null) {
            throw new BizException(CommonErrorCode.PARAM_INVALID,
                    "source 仅支持 web、api、cli、system");
        }
        return source.getCode();
    }

    /**
     * 校验时间范围。
     *
     * @param from 开始时间
     * @param to   结束时间
     */
    private void validateRange(LocalDateTime from, LocalDateTime to) {
        if (from == null || to == null) {
            return;
        }
        if (to.isBefore(from)) {
            throw new BizException(CommonErrorCode.PARAM_INVALID, "结束时间不能早于开始时间");
        }
        if (Duration.between(from, to).compareTo(Duration.ofDays(MAX_RANGE_DAYS)) > 0) {
            throw new BizException(CommonErrorCode.PARAM_INVALID, "审计日志查询时间范围不能超过 90 天");
        }
    }

    /**
     * 校验字符串长度。
     *
     * @param value     值
     * @param maxLength 最大长度
     * @param fieldName 字段名
     */
    private void validateLength(String value, int maxLength, String fieldName) {
        if (value != null && value.length() > maxLength) {
            throw new BizException(CommonErrorCode.PARAM_INVALID,
                    fieldName + " 长度不能超过 " + maxLength);
        }
    }

    /**
     * 去空白，空字符串返回 null。
     *
     * @param value 原始值
     * @return 去空白后的值
     */
    private String trimToNull(String value) {
        if (!StringUtils.hasText(value)) {
            return null;
        }
        return value.trim();
    }

    /**
     * 审计实体转列表项。
     *
     * @param log 审计实体
     * @return 列表项
     */
    private AuditLogListItemResponse toListItem(AuditLogs log) {
        return AuditLogListItemResponse.builder()
                .auditId(log.getAuditId())
                .objectType(log.getObjectType())
                .objectId(log.getObjectId())
                .objectName(log.getObjectName())
                .objectPackage(log.getObjectPackage())
                .objectVersion(log.getObjectVersion())
                .operationType(log.getOperationType())
                .status(log.getStatus())
                .operatorId(log.getOperatorId())
                .operatorName(log.getOperatorName())
                .source(log.getSource())
                .durationMs(log.getDurationMs())
                .createTime(log.getCreateTime())
                .build();
    }
}
