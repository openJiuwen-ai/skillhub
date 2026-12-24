package com.openjiuwen.common.security;

import com.openjiuwen.common.error.BizException;
import com.openjiuwen.common.error.CommonErrorCode;
import lombok.Getter;
import org.springframework.http.HttpStatus;

/**
 * 资源访问判定结果。
 *
 * <p>约定使用统一错误码表达拒绝原因：401（未登录/令牌无效）、403（无权限）、404（资源不存在或私有资源不泄露）、
 * 410（资产/版本已下架）、422（授权版本未过审）以及 400（判定参数不合法）。
 */
@Getter
public final class AccessDecision {

    /** 是否允许访问 */
    private final boolean allowed;

    /** 拒绝时的统一错误码；允许时为 null */
    private final CommonErrorCode errorCode;

    /** 面向调用方的提示信息 */
    private final String message;

    /**
     * 内部构造。
     *
     * @param allowed   是否允许
     * @param errorCode 错误码
     * @param message   提示信息
     */
    private AccessDecision(boolean allowed, CommonErrorCode errorCode, String message) {
        this.allowed = allowed;
        this.errorCode = errorCode;
        this.message = message;
    }

    /**
     * 构造允许结果。
     *
     * @return 允许
     */
    public static AccessDecision allow() {
        return new AccessDecision(true, null, "允许访问");
    }

    /**
     * 构造拒绝结果，使用错误码默认提示。
     *
     * @param errorCode 错误码
     * @return 拒绝
     */
    public static AccessDecision deny(CommonErrorCode errorCode) {
        if (errorCode == null) {
            throw new IllegalArgumentException("拒绝结果的错误码不能为空");
        }
        return new AccessDecision(false, errorCode, errorCode.getMessage());
    }

    /**
     * 构造拒绝结果，使用自定义提示。
     *
     * @param errorCode 错误码
     * @param message   自定义提示
     * @return 拒绝
     */
    public static AccessDecision deny(CommonErrorCode errorCode, String message) {
        if (errorCode == null) {
            throw new IllegalArgumentException("拒绝结果的错误码不能为空");
        }
        return new AccessDecision(false, errorCode, message);
    }

    /**
     * 获取本决策对应的 HTTP 状态码。
     *
     * @return 允许为 200，拒绝为对应错误码的 HTTP 状态
     */
    public HttpStatus getHttpStatus() {
        return allowed ? HttpStatus.OK : errorCode.getHttpStatus();
    }

    /**
     * 拒绝时抛出统一业务异常，允许时无操作。
     */
    public void throwIfDenied() {
        if (!allowed) {
            throw new BizException(errorCode, message);
        }
    }
}
