package com.openjiuwen.common.result;

import com.openjiuwen.common.error.CommonErrorCode;
import com.openjiuwen.common.error.ErrorCode;
import com.openjiuwen.common.trace.TraceContext;
import lombok.Getter;
import lombok.Setter;

import java.io.Serializable;

/**
 * 统一响应体。
 *
 * <p>字段约定：
 * <ul>
 *     <li>{@code code}：成功为 200，失败为错误码（见 {@link ErrorCode}）</li>
 *     <li>{@code message}：面向调用方的提示信息</li>
 *     <li>{@code data}：业务数据，失败时为 null</li>
 *     <li>{@code traceId}：链路追踪 ID，与响应头 X-Trace-Id 一致</li>
 *     <li>{@code timestamp}：服务端时间戳（毫秒）</li>
 * </ul>
 * null 字段默认保留，不省略。
 */
@Getter
@Setter
public class Result<T> implements Serializable {

    private static final long serialVersionUID = 1L;

    /** 业务状态码，成功为 200 */
    private int code;

    /** 提示信息 */
    private String message;

    /** 业务数据 */
    private T data;

    /** 链路追踪 ID */
    private String traceId;

    /** 服务端时间戳（毫秒） */
    private long timestamp;

    /**
     * 创建响应体并填充当前时间戳与 traceId。
     */
    public Result() {
        this.timestamp = System.currentTimeMillis();
        this.traceId = TraceContext.currentTraceId();
    }

    /**
     * 构造无数据成功响应。
     *
     * @param <T> 数据类型
     * @return 成功响应
     */
    public static <T> Result<T> success() {
        return success(null);
    }

    /**
     * 构造带数据的成功响应。
     *
     * @param data 业务数据
     * @param <T>  数据类型
     * @return 成功响应
     */
    public static <T> Result<T> success(T data) {
        return success(CommonErrorCode.SUCCESS.getMessage(), data);
    }

    /**
     * 构造带自定义提示与数据的成功响应。
     *
     * @param message 提示信息
     * @param data    业务数据
     * @param <T>     数据类型
     * @return 成功响应
     */
    public static <T> Result<T> success(String message, T data) {
        Result<T> result = new Result<>();
        result.setCode(CommonErrorCode.SUCCESS.getCode());
        result.setMessage(message);
        result.setData(data);
        return result;
    }

    /**
     * 根据错误码构造失败响应。
     *
     * @param errorCode 错误码
     * @param <T>       数据类型
     * @return 失败响应
     */
    public static <T> Result<T> fail(ErrorCode errorCode) {
        return fail(errorCode.getCode(), errorCode.getMessage());
    }

    /**
     * 根据错误码数值与提示构造失败响应。
     *
     * @param code    错误码
     * @param message 提示信息
     * @param <T>     数据类型
     * @return 失败响应
     */
    public static <T> Result<T> fail(int code, String message) {
        Result<T> result = new Result<>();
        result.setCode(code);
        result.setMessage(message);
        return result;
    }
}
