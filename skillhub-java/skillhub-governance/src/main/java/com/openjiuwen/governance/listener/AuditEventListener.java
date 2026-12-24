package com.openjiuwen.governance.listener;

import com.openjiuwen.common.audit.AuditLogWriter;
import com.openjiuwen.common.event.AuditEvent;
import org.springframework.context.event.EventListener;
import org.springframework.stereotype.Component;

/**
 * 审计事件监听适配器。
 *
 * <p>保留事件驱动入口，供业务模块通过 Spring 事件提交审计；实际写入统一委托给
 * {@link AuditLogWriter}，避免出现多套审计写入逻辑。
 */
@Component
public class AuditEventListener {

    private final AuditLogWriter auditLogWriter;

    /**
     * 构造审计事件监听器。
     *
     * @param auditLogWriter 审计日志写入服务
     */
    public AuditEventListener(AuditLogWriter auditLogWriter) {
        this.auditLogWriter = auditLogWriter;
    }

    /**
     * 处理审计事件。
     *
     * @param event 审计事件
     */
    @EventListener
    public void onAuditEvent(AuditEvent event) {
        if (event == null) {
            return;
        }
        auditLogWriter.write(event);
    }
}
