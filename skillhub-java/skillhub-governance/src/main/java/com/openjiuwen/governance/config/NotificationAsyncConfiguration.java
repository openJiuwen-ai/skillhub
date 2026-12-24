package com.openjiuwen.governance.config;

import org.springframework.context.annotation.Configuration;
import org.springframework.scheduling.annotation.EnableAsync;

/**
 * 治理模块异步配置：启用 {@code @Async}，用于通知事件的后台发送与失败重试。
 *
 * <p>与认证模块的异步配置共同使用 {@code applicationTaskExecutor}：Boot 自动配置存在其他
 * Executor 时会回退，由 common 的 {@code ApplicationTaskExecutorConfiguration} 补回。
 */
@Configuration
@EnableAsync
public class NotificationAsyncConfiguration {
}
