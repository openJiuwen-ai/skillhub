package com.openjiuwen.common.scheduler;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.time.Duration;

/**
 * 定时任务定义。
 *
 * <p>只描述任务元数据与分布式锁租期，实际执行由调用方通过
 * {@link SchedulerTaskExecutor#execute(SchedulerTaskDefinition, Runnable)} 触发。
 */
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class SchedulerTaskDefinition {

    /** 任务唯一 ID，用于分布式锁与状态登记 */
    private String taskId;

    /** 任务展示名 */
    private String name;

    /** 触发 cron 表达式 */
    private String cron;

    /** 分布式锁最长持有时间；为空时使用框架默认值 */
    private Duration lockAtMostFor;

    /** 任务说明 */
    private String description;
}
