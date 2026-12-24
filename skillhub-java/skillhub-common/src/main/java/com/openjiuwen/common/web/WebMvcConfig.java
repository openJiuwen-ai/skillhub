package com.openjiuwen.common.web;

import org.springframework.context.annotation.Configuration;
import org.springframework.format.FormatterRegistry;
import org.springframework.lang.NonNull;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.method.HandlerTypePredicate;
import org.springframework.web.servlet.config.annotation.PathMatchConfigurer;
import org.springframework.web.servlet.config.annotation.WebMvcConfigurer;

/**
 * Spring MVC 公共配置：统一接口版本前缀与字符串编码枚举参数转换。
 *
 * <p>所有 REST Controller 统一挂载 {@code /api/v1} 前缀；移除 Spring 默认的“按枚举名转换”后
 * 注册按 {@code getCode()} 转换的工厂，保证请求参数、路径参数与 JSON 一样使用字符串编码。
 */
@Configuration
public class WebMvcConfig implements WebMvcConfigurer {

    /** 对外 REST 接口统一前缀 */
    private static final String API_PREFIX = "/api/v1";

    /**
     * 为所有 REST Controller 统一添加接口版本前缀，Controller 上只写业务路径。
     *
     * @param configurer 路径匹配配置
     */
    @Override
    public void configurePathMatch(@NonNull PathMatchConfigurer configurer) {
        configurer.addPathPrefix(API_PREFIX, HandlerTypePredicate.forAnnotation(RestController.class));
    }

    /**
     * 注册按字符串编码转换枚举的转换器工厂，替换 Spring 默认按枚举名转换的方式。
     *
     * @param registry 格式化注册表
     */
    @Override
    public void addFormatters(@NonNull FormatterRegistry registry) {
        registry.removeConvertible(String.class, Enum.class);
        registry.addConverterFactory(new StringCodeEnumConverterFactory());
    }
}
