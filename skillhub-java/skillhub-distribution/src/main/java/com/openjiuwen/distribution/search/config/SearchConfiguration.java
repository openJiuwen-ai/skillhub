package com.openjiuwen.distribution.search.config;

import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Configuration;

/** 只注册属性，外部客户端按开关装配且延迟连接，避免启动阶段修改远端集合。 */
@Configuration
@EnableConfigurationProperties(SearchProperties.class)
public class SearchConfiguration { }
