package com.openjiuwen.iam.config;

import org.springframework.context.annotation.Configuration;
import org.springframework.scheduling.annotation.EnableScheduling;

/**
 * 认证模块定时任务配置。
 *
 * <p>启用 Spring 定时任务，用于每小时清理空闲超过 7 天的登录令牌。
 */
@Configuration
@EnableScheduling
public class AuthSchedulingConfiguration {
}
