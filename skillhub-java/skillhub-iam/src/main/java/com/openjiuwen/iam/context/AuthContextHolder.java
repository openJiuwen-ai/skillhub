package com.openjiuwen.iam.context;

import com.openjiuwen.common.error.BizException;
import com.openjiuwen.common.error.CommonErrorCode;
import jakarta.servlet.http.HttpServletRequest;

/**
 * 当前请求的 {@link AuthContext} 存取工具。
 *
 * <p>认证模块的 {@code AuthFilter} 在令牌校验通过后写入请求属性；本模块 Controller 可直接读取，避免重复解析令牌。
 */
public final class AuthContextHolder {

    /** 请求属性名 */
    public static final String REQUEST_ATTRIBUTE = AuthContext.class.getName();

    /** 工具类禁止实例化。 */
    private AuthContextHolder() {
    }

    /**
     * 读取当前请求认证上下文。
     *
     * @param request HTTP 请求
     * @return 认证上下文；未认证时返回 null
     */
    public static AuthContext get(HttpServletRequest request) {
        if (request == null) {
            return null;
        }
        Object value = request.getAttribute(REQUEST_ATTRIBUTE);
        return value instanceof AuthContext context ? context : null;
    }

    /**
     * 读取当前请求认证上下文，不存在时抛出未登录异常。
     *
     * @param request HTTP 请求
     * @return 认证上下文
     */
    public static AuthContext require(HttpServletRequest request) {
        AuthContext context = get(request);
        if (context == null) {
            throw new BizException(CommonErrorCode.UNAUTHORIZED);
        }
        return context;
    }

    /**
     * 设置当前请求认证上下文。
     *
     * @param request HTTP 请求
     * @param context 认证上下文
     */
    public static void set(HttpServletRequest request, AuthContext context) {
        if (request != null) {
            request.setAttribute(REQUEST_ATTRIBUTE, context);
        }
    }
}
