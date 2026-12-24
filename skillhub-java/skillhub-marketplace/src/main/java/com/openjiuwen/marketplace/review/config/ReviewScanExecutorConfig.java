package com.openjiuwen.marketplace.review.config;

import com.openjiuwen.common.trace.TraceTaskDecorator;
import com.openjiuwen.common.util.ThreadExecutorUtils;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.scheduling.annotation.EnableScheduling;
import org.springframework.scheduling.concurrent.ThreadPoolTaskExecutor;

import java.util.concurrent.ThreadPoolExecutor;

/**
 * 审核扫描线程池配置。
 *
 * <p>参考 jgk_ai-scenario 的线程池隔离思路：审核扫描使用独立线程池，避免占用公共线程池；
 * 线程池有界并携带 traceId/MDC 上下文。线程池仅负责异步执行，任务丢失由定时补偿任务兜底。
 */
@Configuration
@EnableScheduling
public class ReviewScanExecutorConfig {

    /**
     * 审核扫描专用线程池。
     *
     * @param traceTaskDecorator traceId 上下文传递装饰器
     * @param coreSize           核心线程数
     * @param maxSize            最大线程数
     * @param queueCapacity      队列容量
     * @return 审核扫描线程池
     */
    @Bean(name = "reviewScanExecutor")
    public ThreadPoolTaskExecutor reviewScanExecutor(
            TraceTaskDecorator traceTaskDecorator,
            @Value("${skillhub.review.scan.executor.core-size:2}") int coreSize,
            @Value("${skillhub.review.scan.executor.max-size:8}") int maxSize,
            @Value("${skillhub.review.scan.executor.queue-capacity:100}") int queueCapacity) {
        int normalizedCore = Math.max(coreSize, 1);
        int normalizedMax = Math.max(maxSize, normalizedCore);
        int normalizedQueue = Math.max(queueCapacity, 1);
        // 请求线程不执行业务扫描；队列满时拒绝，由定时补偿任务重新投递
        return ThreadExecutorUtils.createTaskExecutor("review-scan-", normalizedCore, normalizedMax,
                normalizedQueue, traceTaskDecorator, new ThreadPoolExecutor.AbortPolicy());
    }
}
