package com.openjiuwen.iam.interceptor;

import com.openjiuwen.iam.context.AuthContext;
import com.openjiuwen.iam.context.AuthContextHolder;
import com.openjiuwen.common.enums.RolePermissions;
import com.openjiuwen.common.error.BizException;
import com.openjiuwen.common.error.CommonErrorCode;
import com.openjiuwen.common.security.RequireLogin;
import com.openjiuwen.common.security.RequirePermission;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.core.annotation.AnnotatedElementUtils;
import org.springframework.stereotype.Component;
import org.springframework.web.method.HandlerMethod;
import org.springframework.web.servlet.HandlerInterceptor;

import java.util.EnumSet;

/**
 * 功能级 RBAC 授权拦截器。
 *
 * <p>职责边界：登录认证已由 {@link com.openjiuwen.iam.filter.AuthFilter} 统一完成并写入请求属性，
 * 本拦截器只负责读取认证上下文并执行 Controller 方法/类上的授权注解：
 * <ul>
 *     <li>{@link RequirePermission}：要求登录且角色权限码全部满足，未登录 401、权限不足 403；
 *         类级与方法级注解同时存在时取并集，二者要求的权限码都必须满足；</li>
 *     <li>{@link RequireLogin}：仅要求登录；类级与方法级任一存在即要求登录；</li>
 *     <li>无注解的接口不再强制登录（Filter 已按公开白名单决定匿名放行或拒绝）。</li>
 * </ul>
 */
@Component
public class AuthInterceptor implements HandlerInterceptor {

    /**
     * 请求进入 Controller 前完成授权注解校验。
     *
     * @param request  HTTP 请求
     * @param response HTTP 响应
     * @param handler  处理器
     * @return 是否继续执行处理器
     */
    @Override
    public boolean preHandle(HttpServletRequest request, HttpServletResponse response, Object handler) {
        if (!(handler instanceof HandlerMethod handlerMethod)) {
            return true;
        }
        RequireLogin methodLogin = AnnotatedElementUtils.findMergedAnnotation(handlerMethod.getMethod(),
                RequireLogin.class);
        RequireLogin classLogin = AnnotatedElementUtils.findMergedAnnotation(handlerMethod.getBeanType(),
                RequireLogin.class);
        RequirePermission methodPermission = AnnotatedElementUtils.findMergedAnnotation(handlerMethod.getMethod(),
                RequirePermission.class);
        RequirePermission classPermission = AnnotatedElementUtils.findMergedAnnotation(handlerMethod.getBeanType(),
                RequirePermission.class);

        EnumSet<RolePermissions> requiredPermissions = EnumSet.noneOf(RolePermissions.class);
        collectPermissions(requiredPermissions, classPermission);
        collectPermissions(requiredPermissions, methodPermission);
        boolean authRequired = methodLogin != null || classLogin != null || !requiredPermissions.isEmpty();

        AuthContext context = AuthContextHolder.get(request);
        if (authRequired && context == null) {
            // Filter 已默认拒绝非公开接口；这里对白名单中仍声明了登录/权限注解的接口做兜底
            throw new BizException(CommonErrorCode.UNAUTHORIZED);
        }
        for (RolePermissions permission : requiredPermissions) {
            if (!context.hasPermission(permission)) {
                throw new BizException(CommonErrorCode.FORBIDDEN);
            }
        }
        return true;
    }

    /**
     * 收集注解中声明的权限码，类级与方法级要求取并集。
     *
     * @param target      权限码集合
     * @param annotation  权限注解，可为空
     */
    private void collectPermissions(EnumSet<RolePermissions> target, RequirePermission annotation) {
        if (annotation == null || annotation.value() == null) {
            return;
        }
        for (RolePermissions permission : annotation.value()) {
            if (permission != null) {
                target.add(permission);
            }
        }
    }
}
