package com.openjiuwen.governance.dto;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.time.LocalDateTime;

/**
 * 检索索引重建响应。
 *
 * <p>返回本次触发的任务 ID、重建模式及任务最近一次执行状态；任务状态同时可在
 * {@code GET /api/v1/admin/scheduler/tasks} 查询。
 */
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class SearchIndexRebuildResponse {

    /** 是否成功获取 ShedLock 锁并执行任务 */
    private boolean accepted;

    /** 任务 ID，固定为 index-rebuild */
    private String taskId;

    /** 本次请求的重建模式：incremental / full */
    private String mode;

    /** 任务最近一次执行状态：never / running / success / failed / skipped */
    private String status;

    /** 执行结果或跳过原因 */
    private String message;

    /** 最近一次开始时间（北京时间） */
    private LocalDateTime lastStartTime;

    /** 最近一次结束时间（北京时间） */
    private LocalDateTime lastFinishTime;

    /** 最近一次执行耗时（毫秒） */
    private Long durationMs;
}
