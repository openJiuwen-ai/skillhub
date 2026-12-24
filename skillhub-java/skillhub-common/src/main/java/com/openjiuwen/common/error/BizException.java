package com.openjiuwen.common.error;

import lombok.Getter;
import org.springframework.http.HttpStatus;

/**
 * 业务异常：由业务代码主动抛出，统一由全局异常处理器转换为标准响应体。
 */
@Getter
public class BizException extends RuntimeException {

    private static final long serialVersionUID = 1L;

    /** 业务错误码 */
    private final int code;

    /** 对应的 HTTP 状态码 */
    private final HttpStatus httpStatus;

    /**
     * 使用错误码默认提示构造业务异常。
     *
     * @param errorCode 错误码
     */
    public BizException(ErrorCode errorCode) {
        this(errorCode, errorCode.getMessage(), errorCode.getHttpStatus(), null);
    }

    /**
     * 使用自定义提示构造业务异常。
     *
     * @param errorCode 错误码
     * @param message   自定义提示
     */
    public BizException(ErrorCode errorCode, String message) {
        this(errorCode, message, errorCode.getHttpStatus(), null);
    }

    /**
     * 使用错误码默认提示与根因构造业务异常。
     *
     * @param errorCode 错误码
     * @param cause     根因异常
     */
    public BizException(ErrorCode errorCode, Throwable cause) {
        this(errorCode, errorCode.getMessage(), errorCode.getHttpStatus(), cause);
    }

    /**
     * 使用自定义提示与根因构造业务异常。
     *
     * @param errorCode 错误码
     * @param message   自定义提示
     * @param cause     根因异常
     */
    public BizException(ErrorCode errorCode, String message, Throwable cause) {
        this(errorCode, message, errorCode.getHttpStatus(), cause);
    }

    /**
     * 使用错误码数值与提示构造业务异常，HTTP 状态默认 400。
     *
     * @param code    错误码
     * @param message 提示信息
     */
    public BizException(int code, String message) {
        this(code, message, HttpStatus.BAD_REQUEST, null);
    }

    /**
     * 使用错误码数值、提示与 HTTP 状态构造业务异常。
     *
     * @param code       错误码
     * @param message    提示信息
     * @param httpStatus HTTP 状态
     */
    public BizException(int code, String message, HttpStatus httpStatus) {
        this(code, message, httpStatus, null);
    }

    /**
     * 内部统一构造方法。
     *
     * @param errorCode  错误码枚举
     * @param message    提示信息
     * @param httpStatus HTTP 状态
     * @param cause      根因异常
     */
    private BizException(ErrorCode errorCode, String message, HttpStatus httpStatus, Throwable cause) {
        this(errorCode.getCode(), message, httpStatus, cause);
    }

    /**
     * 内部统一构造方法。
     *
     * @param code       错误码
     * @param message    提示信息
     * @param httpStatus HTTP 状态
     * @param cause      根因异常
     */
    private BizException(int code, String message, HttpStatus httpStatus, Throwable cause) {
        super(message, cause);
        this.code = code;
        this.httpStatus = httpStatus != null ? httpStatus : HttpStatus.BAD_REQUEST;
    }
}
