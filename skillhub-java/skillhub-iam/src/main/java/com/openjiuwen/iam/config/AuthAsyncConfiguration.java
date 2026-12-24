package com.openjiuwen.iam.config;

import org.springframework.context.annotation.Configuration;
import org.springframework.scheduling.annotation.EnableAsync;

/**
 * 认证模块异步配置：启用 {@code @Async}，用于登录令牌最近活跃时间的异步刷新。
 *
 * <p>异步任务使用 {@code applicationTaskExecutor}：Boot 自动配置存在其他 Executor 时会回退，
 * 由 common 的 {@code ApplicationTaskExecutorConfiguration} 补回，并自动装配 traceId 的
 * {@code TraceTaskDecorator}。
 */
@Configuration
@EnableAsync
public class AuthAsyncConfiguration {
}
