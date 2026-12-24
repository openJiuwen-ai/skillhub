package com.openjiuwen.common.audit;

import com.openjiuwen.common.event.AuditEvent;

/**
 * 审计日志写入服务契约（内部能力）。
 *
 * <p>各业务模块只注入并调用本接口，不直接访问或 insert 审计表；唯一实现位于
 * {@code skillhub-governance}，负责把审计事件写入 {@code audit_logs}。
 * 成功审计参与调用方事务，失败审计（{@code status=failed}）由实现使用独立事务写入。
 */
public interface AuditLogWriter {

    /**
     * 写入一条审计日志。
     *
     * @param event 审计事件
     */
    void write(AuditEvent event);
}
