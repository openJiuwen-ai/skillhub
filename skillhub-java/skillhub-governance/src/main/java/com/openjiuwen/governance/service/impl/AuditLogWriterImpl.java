package com.openjiuwen.governance.service.impl;

import com.openjiuwen.common.audit.AuditLogWriter;
import com.openjiuwen.common.constant.TimeConstants;
import com.openjiuwen.common.event.AuditEvent;
import com.openjiuwen.governance.entity.AuditLogs;
import com.openjiuwen.governance.service.AuditLogsService;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.util.StringUtils;

import java.time.LocalDateTime;

/**
 * 审计日志写入服务实现。
 *
 * <p>业务模块调用 {@link AuditLogWriter#write(AuditEvent)}，由本实现统一写 {@code audit_logs}：
 * <ul>
 *     <li>成功审计：加入调用方事务；写入失败会抛出异常，使调用方业务回滚；</li>
 *     <li>失败审计：事件 {@code status=failed} 时使用 {@code REQUIRES_NEW} 独立事务写入，
 *         避免调用方业务回滚把失败审计一并回滚。</li>
 * </ul>
 */
@Service
public class AuditLogWriterImpl implements AuditLogWriter {

    /** 失败状态 */
    private static final String STATUS_FAILED = "failed";

    private final AuditLogsService auditLogsService;

    private final TransactionTemplate failureTransactionTemplate;

    /**
     * 构造审计日志写入服务。
     *
     * @param auditLogsService   审计日志表级服务
     * @param transactionManager 事务管理器，用于失败审计的独立事务
     */
    public AuditLogWriterImpl(AuditLogsService auditLogsService,
                              PlatformTransactionManager transactionManager) {
        this.auditLogsService = auditLogsService;
        this.failureTransactionTemplate = new TransactionTemplate(transactionManager);
        this.failureTransactionTemplate.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
    }

    /**
     * 写入一条审计日志。
     *
     * @param event 审计事件
     */
    @Override
    public void write(AuditEvent event) {
        if (event == null) {
            return;
        }
        if (!StringUtils.hasText(event.getObjectType())) {
            throw new IllegalArgumentException("审计事件缺少 objectType");
        }
        if (STATUS_FAILED.equalsIgnoreCase(event.getStatus())) {
            failureTransactionTemplate.executeWithoutResult(status -> persist(event));
            return;
        }
        persist(event);
    }

    /**
     * 将事件转换为审计日志并写入。
     *
     * @param event 审计事件
     */
    private void persist(AuditEvent event) {
        AuditLogs auditLog = AuditLogs.builder()
                .objectType(event.getObjectType())
                .objectId(event.getObjectId())
                .objectName(event.getObjectName())
                .objectPackage(event.getObjectPackage())
                .objectVersion(event.getObjectVersion())
                .operationType(defaultIfBlank(event.getOperationType(), "other"))
                .status(defaultIfBlank(event.getStatus(), "success"))
                .operatorId(event.getOperatorId())
                .operatorName(event.getOperatorName())
                .source(defaultIfBlank(event.getSource(), "system"))
                .durationMs(event.getDurationMs())
                .createTime(event.getCreateTime() != null
                        ? event.getCreateTime() : LocalDateTime.now(TimeConstants.ZONE))
                .build();
        if (!auditLogsService.save(auditLog)) {
            throw new IllegalStateException("审计日志写入失败");
        }
    }

    /**
     * 空字符串时返回默认值。
     *
     * @param value        原值
     * @param defaultValue 默认值
     * @return 非空原值或默认值
     */
    private String defaultIfBlank(String value, String defaultValue) {
        return StringUtils.hasText(value) ? value : defaultValue;
    }
}
