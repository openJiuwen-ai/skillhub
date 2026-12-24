package com.openjiuwen.governance.config;

import org.springframework.context.annotation.Configuration;
import org.springframework.scheduling.annotation.EnableScheduling;

/**
 * 治理模块定时任务配置。
 *
 * <p>启用 Spring 定时任务，用于下载/浏览统计补算、通知清理与检索索引每日全量校准。
 */
@Configuration
@EnableScheduling
public class GovernanceSchedulingConfiguration {
}
