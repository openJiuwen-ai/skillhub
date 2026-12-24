package com.openjiuwen.common.scheduler;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.time.LocalDateTime;

/**
 * 定时任务最近一次执行状态。
 */
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class SchedulerTaskStatus {

    /** 任务唯一 ID */
    private String taskId;

    /** 任务展示名 */
    private String name;

    /** 触发 cron 表达式 */
    private String cron;

    /** 最近一次执行状态 */
    private SchedulerTaskState status;

    /** 最近一次开始时间（北京时间） */
    private LocalDateTime lastStartTime;

    /** 最近一次结束时间（北京时间） */
    private LocalDateTime lastFinishTime;

    /** 最近一次执行耗时（毫秒） */
    private Long durationMs;

    /** 执行结果或跳过原因 */
    private String message;
}
