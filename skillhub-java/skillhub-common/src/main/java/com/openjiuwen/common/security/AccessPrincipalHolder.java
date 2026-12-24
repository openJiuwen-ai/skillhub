package com.openjiuwen.common.security;

import com.openjiuwen.common.error.BizException;
import com.openjiuwen.common.error.CommonErrorCode;
import jakarta.servlet.http.HttpServletRequest;

/**
 * 当前请求的 {@link AccessPrincipal} 存取工具。
 *
 * <p>认证模块的登录认证过滤器在令牌校验通过后把主体写入请求属性，各业务模块控制器可直接读取，
 * 再调用 {@link AccessEvaluator} 做资源级判定。
 */
public final class AccessPrincipalHolder {

    /** 请求属性名 */
    public static final String REQUEST_ATTRIBUTE = AccessPrincipal.class.getName();

    /** 工具类禁止实例化。 */
    private AccessPrincipalHolder() {
    }

    /**
     * 读取当前请求主体。
     *
     * @param request HTTP 请求
     * @return 主体；未登录或未解析时返回 null
     */
    public static AccessPrincipal get(HttpServletRequest request) {
        if (request == null) {
            return null;
        }
        Object value = request.getAttribute(REQUEST_ATTRIBUTE);
        return value instanceof AccessPrincipal principal ? principal : null;
    }

    /**
     * 读取当前请求主体，不存在时抛出未登录异常。
     *
     * @param request HTTP 请求
     * @return 当前主体
     */
    public static AccessPrincipal require(HttpServletRequest request) {
        AccessPrincipal principal = get(request);
        if (principal == null) {
            throw new BizException(CommonErrorCode.UNAUTHORIZED);
        }
        return principal;
    }

    /**
     * 读取当前真实登录用户；匿名返回未登录，群组密钥没有用户 ID 返回无权限。
     *
     * @param request HTTP 请求
     * @return 真实登录用户主体
     */
    public static AccessPrincipal requireUser(HttpServletRequest request) {
        AccessPrincipal principal = require(request);
        String userId = principal.getUserId();
        if (userId == null || userId.isBlank()) {
            throw new BizException(principal.isGroupKey()
                    ? CommonErrorCode.FORBIDDEN
                    : CommonErrorCode.UNAUTHORIZED);
        }
        return principal;
    }

    /**
     * 设置当前请求主体。
     *
     * @param request   HTTP 请求
     * @param principal 访问主体
     */
    public static void set(HttpServletRequest request, AccessPrincipal principal) {
        if (request != null) {
            request.setAttribute(REQUEST_ATTRIBUTE, principal);
        }
    }
}
