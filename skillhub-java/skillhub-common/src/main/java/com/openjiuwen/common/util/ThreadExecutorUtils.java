package com.openjiuwen.common.util;

import org.springframework.core.task.TaskDecorator;
import org.springframework.scheduling.concurrent.ThreadPoolTaskExecutor;

import java.util.concurrent.RejectedExecutionHandler;
import java.util.concurrent.ThreadPoolExecutor;

/**
 * 公共线程池创建工具。
 *
 * <p>参考 jgk_ai-scenario 的 ThreadExecutorUtils 统一创建线程池，本项目按 Spring Boot 运行方式适配为
 * 创建 Spring 管理的 {@link ThreadPoolTaskExecutor}：线程命名、有界队列、拒绝策略、优雅关闭和任务装饰器
 * 统一由本工具设置，业务模块只声明自己的池参数和 Bean。
 *
 * <p>约定：
 * <ul>
 *     <li>禁止业务模块直接使用无界队列或自行 new ThreadPoolExecutor</li>
 *     <li>线程池必须有界，线程名前缀明确，便于日志与监控定位</li>
 *     <li>异步任务接入 traceId/MDC 时传入 {@link TaskDecorator}，由 Spring 生命周期管理关闭</li>
 *     <li>默认拒绝策略为 AbortPolicy，由业务决定跳过、补偿或告警，不反压请求线程</li>
 * </ul>
 */
public final class ThreadExecutorUtils {

    /** 任务关闭等待时间（秒） */
    private static final int AWAIT_TERMINATION_SECONDS = 30;

    /**
     * 工具类禁止实例化。
     */
    private ThreadExecutorUtils() {
    }

    /**
     * 创建带默认拒绝策略的 Spring 线程池任务执行器。
     *
     * @param threadNamePrefix 线程名前缀
     * @param corePoolSize     核心线程数
     * @param maxPoolSize      最大线程数
     * @param queueCapacity    有界队列容量
     * @param taskDecorator    任务装饰器，可为空
     * @return 未初始化的 Spring 线程池执行器（由 Spring 容器初始化并管理生命周期）
     */
    public static ThreadPoolTaskExecutor createTaskExecutor(String threadNamePrefix,
                                                             int corePoolSize,
                                                             int maxPoolSize,
                                                             int queueCapacity,
                                                             TaskDecorator taskDecorator) {
        return createTaskExecutor(threadNamePrefix, corePoolSize, maxPoolSize, queueCapacity,
                taskDecorator, new ThreadPoolExecutor.AbortPolicy());
    }

    /**
     * 创建 Spring 线程池任务执行器。
     *
     * @param threadNamePrefix      线程名前缀
     * @param corePoolSize          核心线程数
     * @param maxPoolSize           最大线程数
     * @param queueCapacity         有界队列容量
     * @param taskDecorator         任务装饰器，可为空
     * @param rejectedExecutionHandler 拒绝策略
     * @return 未初始化的 Spring 线程池执行器（由 Spring 容器初始化并管理生命周期）
     */
    public static ThreadPoolTaskExecutor createTaskExecutor(String threadNamePrefix,
                                                             int corePoolSize,
                                                             int maxPoolSize,
                                                             int queueCapacity,
                                                             TaskDecorator taskDecorator,
                                                             RejectedExecutionHandler rejectedExecutionHandler) {
        if (threadNamePrefix == null || threadNamePrefix.isBlank()) {
            throw new IllegalArgumentException("线程名前缀不能为空");
        }
        if (corePoolSize < 1 || maxPoolSize < 1 || queueCapacity < 1) {
            throw new IllegalArgumentException("线程池参数必须为正数");
        }
        if (maxPoolSize < corePoolSize) {
            throw new IllegalArgumentException("最大线程数不能小于核心线程数");
        }
        if (rejectedExecutionHandler == null) {
            throw new IllegalArgumentException("拒绝策略不能为空");
        }
        ThreadPoolTaskExecutor executor = new ThreadPoolTaskExecutor();
        executor.setCorePoolSize(corePoolSize);
        executor.setMaxPoolSize(maxPoolSize);
        executor.setQueueCapacity(queueCapacity);
        executor.setThreadNamePrefix(threadNamePrefix);
        if (taskDecorator != null) {
            executor.setTaskDecorator(taskDecorator);
        }
        executor.setRejectedExecutionHandler(rejectedExecutionHandler);
        executor.setWaitForTasksToCompleteOnShutdown(true);
        executor.setAwaitTerminationSeconds(AWAIT_TERMINATION_SECONDS);
        return executor;
    }
}
