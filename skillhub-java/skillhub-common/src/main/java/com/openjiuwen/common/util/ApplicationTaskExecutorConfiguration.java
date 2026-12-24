package com.openjiuwen.common.util;

import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.boot.task.ThreadPoolTaskExecutorBuilder;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.scheduling.concurrent.ThreadPoolTaskExecutor;

/**
 * 应用公共异步线程池配置。
 *
 * <p>Spring Boot 检测到容器中已有任意 {@link java.util.concurrent.Executor} Bean
 * （例如审核扫描专用线程池）时会放弃自动装配 {@code applicationTaskExecutor}。
 * 登录令牌和群组访问密钥的活跃时间刷新显式按该 Bean 名称使用 {@code @Async}，
 * 缺少时请求阶段会抛 {@code NoSuchBeanDefinitionException}。这里按 Boot 的线程池
 * 构建器补回同名 Bean，继续使用 {@code spring.task.execution.*} 参数和唯一的
 * {@link org.springframework.core.task.TaskDecorator}。
 */
@Configuration(proxyBeanMethods = false)
public class ApplicationTaskExecutorConfiguration {

    /** Spring Boot 约定的应用异步线程池 Bean 名称 */
    public static final String APPLICATION_TASK_EXECUTOR_BEAN_NAME = "applicationTaskExecutor";

    /**
     * 提供应用公共异步线程池；容器已有同名 Bean 时不覆盖。
     *
     * @param builder Spring Boot 线程池构建器；自动读取 spring.task.execution.* 配置
     * @return 应用公共异步线程池
     */
    @Bean(name = APPLICATION_TASK_EXECUTOR_BEAN_NAME)
    @ConditionalOnMissingBean(name = APPLICATION_TASK_EXECUTOR_BEAN_NAME)
    public ThreadPoolTaskExecutor applicationTaskExecutor(ThreadPoolTaskExecutorBuilder builder) {
        return builder.build();
    }
}
