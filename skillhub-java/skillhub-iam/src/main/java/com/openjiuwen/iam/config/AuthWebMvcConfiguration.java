package com.openjiuwen.iam.config;

import com.openjiuwen.iam.interceptor.AuthInterceptor;
import org.springframework.context.annotation.Configuration;
import org.springframework.web.servlet.config.annotation.InterceptorRegistry;
import org.springframework.web.servlet.config.annotation.WebMvcConfigurer;

/**
 * 认证模块 Web MVC 配置：注册功能级 RBAC 授权拦截器。
 *
 * <p>登录认证由 {@code AuthFilter} 在进入 DispatcherServlet 前统一处理；本配置注册的拦截器
 * 只负责 {@code @RequireLogin} / {@code @RequirePermission} 授权校验。仅拦截业务 API
 * （{@code /api/**}），不拦截 Actuator 健康检查与静态资源。
 */
@Configuration
public class AuthWebMvcConfiguration implements WebMvcConfigurer {

    private final AuthInterceptor authInterceptor;

    /**
     * 构造 Web MVC 配置。
     *
     * @param authInterceptor 鉴权拦截器
     */
    public AuthWebMvcConfiguration(AuthInterceptor authInterceptor) {
        this.authInterceptor = authInterceptor;
    }

    /**
     * 注册鉴权拦截器。
     *
     * @param registry 拦截器注册表
     */
    @Override
    public void addInterceptors(InterceptorRegistry registry) {
        registry.addInterceptor(authInterceptor).addPathPatterns("/api/**");
    }
}
