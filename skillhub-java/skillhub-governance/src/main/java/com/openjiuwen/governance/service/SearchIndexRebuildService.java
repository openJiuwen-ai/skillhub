package com.openjiuwen.governance.service;

import com.openjiuwen.common.audit.AuditLogWriter;
import com.openjiuwen.common.constant.TimeConstants;
import com.openjiuwen.common.enums.SearchIndexRebuildMode;
import com.openjiuwen.common.error.BizException;
import com.openjiuwen.common.error.CommonErrorCode;
import com.openjiuwen.common.event.AuditEvent;
import com.openjiuwen.common.event.SearchIndexRebuildEvent;
import com.openjiuwen.common.scheduler.SchedulerTaskDefinition;
import com.openjiuwen.common.scheduler.SchedulerTaskExecutor;
import com.openjiuwen.common.scheduler.SchedulerTaskState;
import com.openjiuwen.common.scheduler.SchedulerTaskStatus;
import com.openjiuwen.common.security.AccessPrincipal;
import com.openjiuwen.governance.dto.SearchIndexRebuildResponse;
import jakarta.annotation.PostConstruct;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.util.StringUtils;

import java.time.Duration;
import java.time.LocalDateTime;
import java.util.Locale;

/**
 * 检索索引重建任务服务。
 *
 * <p>手动触发与每日定时全量校准共用任务 ID {@code index-rebuild}，通过
 * {@link SchedulerTaskExecutor} 获取 ShedLock 分布式锁、记录最近一次执行状态，并同步发布
 * {@link SearchIndexRebuildEvent} 交给 asset-public 检索索引模块消费。重建成功/失败写入审计，
 * 失败审计使用独立事务；同一任务运行期间重复触发不会覆盖运行中状态。
 */
@Service
public class SearchIndexRebuildService {

    private static final Logger log = LoggerFactory.getLogger(SearchIndexRebuildService.class);

    /** 任务 ID */
    public static final String TASK_ID = "index-rebuild";

    /** 每日定时全量校准 cron */
    public static final String TASK_CRON = "0 0 3 * * *";

    /** 任务定义：保留 40 分钟锁租期，避免全量重建中途锁过期导致并发 */
    public static final SchedulerTaskDefinition TASK_DEFINITION = SchedulerTaskDefinition.builder()
            .taskId(TASK_ID)
            .name("检索索引重建")
            .cron(TASK_CRON)
            .lockAtMostFor(Duration.ofMinutes(40))
            .description("增量/全量重建检索索引，使用 ShedLock 防并发")
            .build();

    /** 审计对象类型：配置 */
    private static final String AUDIT_OBJECT_TYPE = "config";

    /** 审计对象 ID：检索索引 */
    private static final String AUDIT_OBJECT_ID = "search-index";

    /** 审计操作：索引重建 */
    private static final String AUDIT_OPERATION = "index.rebuild";

    /** 审计来源：Web 页面 */
    private static final String AUDIT_SOURCE_WEB = "web";

    /** 审计来源：系统定时任务 */
    private static final String AUDIT_SOURCE_SYSTEM = "system";

    /** 审计状态：成功 */
    private static final String AUDIT_STATUS_SUCCESS = "success";

    /** 审计状态：失败 */
    private static final String AUDIT_STATUS_FAILED = "failed";

    private final SchedulerTaskExecutor schedulerTaskExecutor;

    private final ApplicationEventPublisher applicationEventPublisher;

    private final AuditLogWriter auditLogWriter;

    /**
     * 构造检索索引重建服务。
     *
     * @param schedulerTaskExecutor    定时任务执行器（ShedLock 锁与任务状态）
     * @param applicationEventPublisher Spring 事件发布器，用于通知 asset-public 执行索引构建
     * @param auditLogWriter           审计日志写入服务
     */
    public SearchIndexRebuildService(SchedulerTaskExecutor schedulerTaskExecutor,
                                     ApplicationEventPublisher applicationEventPublisher,
                                     AuditLogWriter auditLogWriter) {
        this.schedulerTaskExecutor = schedulerTaskExecutor;
        this.applicationEventPublisher = applicationEventPublisher;
        this.auditLogWriter = auditLogWriter;
    }

    /**
     * 启动时登记任务定义，保证任务未执行前调度状态接口也能看到该任务。
     */
    @PostConstruct
    public void registerScheduledTask() {
        schedulerTaskExecutor.register(TASK_DEFINITION);
    }

    /**
     * 每日定时执行全量检索索引校准。
     */
    @Scheduled(cron = TASK_CRON, zone = TimeConstants.ZONE_ID)
    public void scheduledFullRebuild() {
        executeRebuild(SearchIndexRebuildMode.FULL, null, AUDIT_SOURCE_SYSTEM);
    }

    /**
     * 手动触发检索索引重建。
     *
     * @param modeValue 重建模式；空白按全量处理
     * @param principal 当前操作人
     * @return 触发结果与任务最近一次状态
     */
    public SearchIndexRebuildResponse rebuild(String modeValue, AccessPrincipal principal) {
        return executeRebuild(parseMode(modeValue), principal, AUDIT_SOURCE_WEB);
    }

    /**
     * 执行检索索引重建任务。
     *
     * @param mode      重建模式
     * @param principal 操作人；定时任务为 null
     * @param source    审计来源：web / system
     * @return 触发结果与任务最近一次状态
     */
    private SearchIndexRebuildResponse executeRebuild(SearchIndexRebuildMode mode, AccessPrincipal principal,
                                                      String source) {
        String operatorId = principal == null ? null : principal.getUserId();
        LocalDateTime requestedAt = LocalDateTime.now(TimeConstants.ZONE);
        SearchIndexRebuildEvent event = SearchIndexRebuildEvent.builder()
                .taskId(TASK_ID)
                .mode(mode)
                .requestedAt(requestedAt)
                .build();
        boolean executed = schedulerTaskExecutor.execute(TASK_DEFINITION, () -> {
            log.info("触发检索索引重建 taskId={}, mode={}, operatorId={}", TASK_ID, mode.getCode(), operatorId);
            // 监听器同步执行；异常会交由 SchedulerTaskExecutor 记录为任务失败
            applicationEventPublisher.publishEvent(event);
        });
        SchedulerTaskStatus status = schedulerTaskExecutor.getStatus(TASK_ID);
        // execute 返回 true 表示已获取锁且任务逻辑无异常，即本次重建成功
        boolean success = executed;
        boolean shouldAudit = executed || (status != null && status.getStatus() == SchedulerTaskState.FAILED);
        if (shouldAudit) {
            writeAudit(mode, principal, source, status, success);
        }
        return buildResponse(executed, mode, status);
    }

    /**
     * 解析重建模式，兼容常见字段值大小写与别名。
     *
     * @param modeValue 原始模式值
     * @return 重建模式
     */
    private SearchIndexRebuildMode parseMode(String modeValue) {
        if (!StringUtils.hasText(modeValue)) {
            return SearchIndexRebuildMode.FULL;
        }
        String normalized = modeValue.trim().toLowerCase(Locale.ROOT);
        return switch (normalized) {
            case "incremental", "incr", "delta", "增量", "增量重建" -> SearchIndexRebuildMode.INCREMENTAL;
            case "full", "all", "complete", "全量", "全量重建" -> SearchIndexRebuildMode.FULL;
            default -> throw new BizException(CommonErrorCode.PARAM_INVALID,
                    "mode 仅支持 incremental 或 full");
        };
    }

    /**
     * 构造触发响应。
     *
     * @param executed 是否获取锁并执行任务
     * @param mode     重建模式
     * @param status   任务最近一次状态
     * @return 响应
     */
    private SearchIndexRebuildResponse buildResponse(boolean executed, SearchIndexRebuildMode mode,
                                                     SchedulerTaskStatus status) {
        return SearchIndexRebuildResponse.builder()
                .accepted(executed)
                .taskId(TASK_ID)
                .mode(mode.getCode())
                .status(status == null || status.getStatus() == null ? null : status.getStatus().getCode())
                .message(status == null ? (executed ? "执行成功" : "任务未执行") : status.getMessage())
                .lastStartTime(status == null ? null : status.getLastStartTime())
                .lastFinishTime(status == null ? null : status.getLastFinishTime())
                .durationMs(status == null ? null : status.getDurationMs())
                .build();
    }

    /**
     * 写入索引重建审计；审计失败只记录告警，不影响已完成的索引任务结果。
     *
     * @param mode      重建模式
     * @param principal 操作人
     * @param source    审计来源
     * @param status    任务状态
     * @param success   是否成功
     */
    private void writeAudit(SearchIndexRebuildMode mode, AccessPrincipal principal, String source,
                            SchedulerTaskStatus status, boolean success) {
        AuditEvent event = AuditEvent.builder()
                .objectType(AUDIT_OBJECT_TYPE)
                .objectId(AUDIT_OBJECT_ID)
                .objectName("检索索引（" + mode.getLabel() + "）")
                .operationType(AUDIT_OPERATION)
                .status(success ? AUDIT_STATUS_SUCCESS : AUDIT_STATUS_FAILED)
                .operatorId(principal == null ? null : principal.getUserId())
                .operatorName(resolveOperatorName(principal))
                .source(source)
                .durationMs(status == null || status.getDurationMs() == null
                        ? null : status.getDurationMs().intValue())
                .createTime(LocalDateTime.now(TimeConstants.ZONE))
                .build();
        try {
            auditLogWriter.write(event);
        } catch (RuntimeException ex) {
            log.error("写入检索索引重建审计失败 taskId={}, mode={}", TASK_ID, mode.getCode(), ex);
        }
    }

    /**
     * 解析操作人显示名；优先显示名，其次登录名，最后用户 ID。
     *
     * @param principal 操作主体
     * @return 操作人显示名；匿名返回 null
     */
    private String resolveOperatorName(AccessPrincipal principal) {
        if (principal == null) {
            return null;
        }
        if (StringUtils.hasText(principal.getName())) {
            return principal.getName();
        }
        if (StringUtils.hasText(principal.getLogin())) {
            return principal.getLogin();
        }
        return principal.getUserId();
    }
}
