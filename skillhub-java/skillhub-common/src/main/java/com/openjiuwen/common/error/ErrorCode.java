package com.openjiuwen.common.error;

import org.springframework.http.HttpStatus;

/**
 * 统一错误码契约。
 *
 * <p>错误码分段约定：
 * <ul>
 *     <li>200：成功</li>
 *     <li>10001-10026：公共业务错误码（见 {@link CommonErrorCode}）</li>
 *     <li>10000-19999：系统域（用户、角色、站点配置、通知、审计等）</li>
 *     <li>20000-29999：资产域（资产、版本、分类、互动等）</li>
 *     <li>30000-39999：审核 / 扫描域</li>
 *     <li>40000-49999：搜索 / Git 源域</li>
 *     <li>50000-59999：通用业务与网关 / 鉴权扩展</li>
 *     <li>4xx / 5xx：框架层通用传输错误，与 HTTP 状态码保持一致</li>
 * </ul>
 * 业务错误码默认以 HTTP 400 返回，需要其他状态码时在枚举中覆写 {@link #getHttpStatus()}。
 */
public interface ErrorCode {

    /**
     * 业务错误码。
     */
    int getCode();

    /**
     * 面向调用方的错误提示。
     */
    String getMessage();

    /**
     * 对应的 HTTP 状态码。4xx / 5xx 错误码直接映射，其余业务错误码默认返回 400。
     */
    default HttpStatus getHttpStatus() {
        HttpStatus status = HttpStatus.resolve(getCode());
        if (status != null && status.isError()) {
            return status;
        }
        return HttpStatus.BAD_REQUEST;
    }
}
