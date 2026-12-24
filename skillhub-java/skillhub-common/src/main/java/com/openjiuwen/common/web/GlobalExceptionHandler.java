package com.openjiuwen.common.web;

import com.openjiuwen.common.error.BizException;
import com.openjiuwen.common.error.CommonErrorCode;
import com.openjiuwen.common.error.ErrorCode;
import com.openjiuwen.common.result.Result;
import jakarta.validation.ConstraintViolation;
import jakarta.validation.ConstraintViolationException;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.validation.BindException;
import org.springframework.validation.FieldError;
import org.springframework.web.ErrorResponseException;
import org.springframework.web.HttpMediaTypeNotSupportedException;
import org.springframework.web.HttpRequestMethodNotSupportedException;
import org.springframework.web.bind.MissingServletRequestParameterException;
import org.springframework.web.bind.ServletRequestBindingException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import org.springframework.web.method.annotation.HandlerMethodValidationException;
import org.springframework.web.method.annotation.MethodArgumentTypeMismatchException;
import org.springframework.web.multipart.MaxUploadSizeExceededException;
import org.springframework.web.multipart.support.MissingServletRequestPartException;
import org.springframework.web.servlet.NoHandlerFoundException;
import org.springframework.web.servlet.resource.NoResourceFoundException;

import java.util.ArrayList;
import java.util.List;
import java.util.stream.Collectors;

/**
 * 全局异常处理器：把业务异常、参数校验异常和未知异常统一转换为 {@link Result} 响应。
 *
 * <p>业务异常返回对应 HTTP 状态码，响应体中的 code 与错误码保持一致；
 * 未知异常只返回通用提示，不向调用方暴露堆栈和内部细节。
 */
@RestControllerAdvice
@Order(Ordered.HIGHEST_PRECEDENCE)
public class GlobalExceptionHandler {

    private static final Logger log = LoggerFactory.getLogger(GlobalExceptionHandler.class);

    /** 拼接校验错误时最多保留的字段数量，避免响应体过长 */
    private static final int MAX_VALIDATION_ERRORS = 5;

    /**
     * 处理业务异常，按错误码返回对应 HTTP 状态与统一响应体。
     *
     * @param ex 业务异常
     * @return 统一错误响应
     */
    @ExceptionHandler(BizException.class)
    public ResponseEntity<Result<Void>> handleBizException(BizException ex) {
        log.warn("业务异常 code={}, message={}", ex.getCode(), ex.getMessage());
        return build(ex.getHttpStatus(), ex.getCode(), ex.getMessage());
    }

    /**
     * 处理请求体 / 表单绑定校验异常（含 {@code @Valid @RequestBody}）。
     *
     * @param ex 绑定异常
     * @return 参数校验失败响应
     */
    @ExceptionHandler(BindException.class)
    public ResponseEntity<Result<Void>> handleBindException(BindException ex) {
        String detail = ex.getBindingResult().getFieldErrors().stream()
                .map(this::formatFieldError)
                .distinct()
                .limit(MAX_VALIDATION_ERRORS)
                .collect(Collectors.joining("; "));
        log.warn("参数绑定校验失败: {}", detail);
        return build(CommonErrorCode.PARAM_INVALID, buildValidationMessage(detail));
    }

    /**
     * 处理方法级参数校验异常（{@code @Validated} 或方法参数约束）。
     *
     * @param ex 约束违反异常
     * @return 参数校验失败响应
     */
    @ExceptionHandler(ConstraintViolationException.class)
    public ResponseEntity<Result<Void>> handleConstraintViolation(ConstraintViolationException ex) {
        String detail = ex.getConstraintViolations().stream()
                .map(this::formatViolation)
                .distinct()
                .limit(MAX_VALIDATION_ERRORS)
                .collect(Collectors.joining("; "));
        log.warn("参数校验失败: {}", detail);
        return build(CommonErrorCode.PARAM_INVALID, buildValidationMessage(detail));
    }

    /**
     * 处理 Spring MVC 方法参数校验异常。
     *
     * @param ex 方法参数校验异常
     * @return 参数校验失败响应
     */
    @ExceptionHandler(HandlerMethodValidationException.class)
    public ResponseEntity<Result<Void>> handleHandlerMethodValidation(HandlerMethodValidationException ex) {
        List<String> messages = new ArrayList<>();
        ex.getParameterValidationResults().forEach(result -> {
            String parameterName = result.getMethodParameter().getParameterName();
            String prefix = parameterName != null ? parameterName : "参数";
            result.getResolvableErrors().forEach(error -> {
                String message = error.getDefaultMessage();
                messages.add(prefix + " " + (message != null ? message : "不合法"));
            });
        });
        ex.getCrossParameterValidationResults().forEach(error -> {
            String message = error.getDefaultMessage();
            messages.add(message != null ? message : "参数不合法");
        });
        String detail = messages.stream()
                .distinct()
                .limit(MAX_VALIDATION_ERRORS)
                .collect(Collectors.joining("; "));
        log.warn("方法参数校验失败: {}", detail);
        return build(CommonErrorCode.PARAM_INVALID, buildValidationMessage(detail));
    }

    /**
     * 处理缺少请求参数异常。
     *
     * @param ex 缺少参数异常
     * @return 参数校验失败响应
     */
    @ExceptionHandler(MissingServletRequestParameterException.class)
    public ResponseEntity<Result<Void>> handleMissingParameter(MissingServletRequestParameterException ex) {
        String message = "缺少请求参数：" + ex.getParameterName();
        log.warn(message);
        return build(CommonErrorCode.PARAM_INVALID, message);
    }

    /**
     * 处理 multipart 缺少必填文件，沿用普通缺参的 400/10001 响应，避免误报为系统异常。
     * @param ex 缺少 multipart 部件异常
     * @return 统一参数错误响应
     */
    @ExceptionHandler(MissingServletRequestPartException.class)
    public ResponseEntity<Result<Void>> handleMissingPart(MissingServletRequestPartException ex) {
        return build(CommonErrorCode.PARAM_INVALID, "缺少上传文件参数");
    }

    /**
     * 处理请求绑定异常（如缺少请求头）。
     *
     * @param ex 请求绑定异常
     * @return 参数校验失败响应
     */
    @ExceptionHandler(ServletRequestBindingException.class)
    public ResponseEntity<Result<Void>> handleServletBinding(ServletRequestBindingException ex) {
        log.warn("请求绑定失败: {}", ex.getMessage());
        return build(CommonErrorCode.PARAM_INVALID, "请求参数错误");
    }

    /**
     * 处理参数类型不匹配异常。
     *
     * @param ex 类型不匹配异常
     * @return 参数校验失败响应
     */
    @ExceptionHandler(MethodArgumentTypeMismatchException.class)
    public ResponseEntity<Result<Void>> handleTypeMismatch(MethodArgumentTypeMismatchException ex) {
        String message = "参数类型不匹配：" + ex.getName();
        log.warn(message);
        return build(CommonErrorCode.PARAM_INVALID, message);
    }

    /**
     * 处理请求体无法解析异常（JSON 语法错误、字段类型不匹配等）。
     *
     * @param ex 请求体解析异常
     * @return 参数校验失败响应
     */
    @ExceptionHandler(HttpMessageNotReadableException.class)
    public ResponseEntity<Result<Void>> handleMessageNotReadable(HttpMessageNotReadableException ex) {
        log.warn("请求体解析失败: {}", ex.getMessage());
        return build(CommonErrorCode.PARAM_INVALID, "请求体格式错误或字段类型不匹配");
    }

    /**
     * 处理请求方法不支持异常。
     *
     * @param ex 请求方法不支持异常
     * @return HTTP 405 响应
     */
    @ExceptionHandler(HttpRequestMethodNotSupportedException.class)
    public ResponseEntity<Result<Void>> handleMethodNotSupported(HttpRequestMethodNotSupportedException ex) {
        log.warn("请求方法不支持: {}", ex.getMethod());
        return build(CommonErrorCode.METHOD_NOT_ALLOWED, CommonErrorCode.METHOD_NOT_ALLOWED.getMessage());
    }

    /**
     * 处理请求媒体类型不支持异常。
     *
     * @param ex 媒体类型不支持异常
     * @return HTTP 415 响应
     */
    @ExceptionHandler(HttpMediaTypeNotSupportedException.class)
    public ResponseEntity<Result<Void>> handleMediaTypeNotSupported(HttpMediaTypeNotSupportedException ex) {
        log.warn("请求媒体类型不支持: {}", ex.getContentType());
        return build(CommonErrorCode.UNSUPPORTED_MEDIA_TYPE, CommonErrorCode.UNSUPPORTED_MEDIA_TYPE.getMessage());
    }

    /**
     * 处理上传内容超过大小限制异常。
     *
     * @param ex 上传超限异常
     * @return HTTP 413 响应
     */
    @ExceptionHandler(MaxUploadSizeExceededException.class)
    public ResponseEntity<Result<Void>> handleMaxUploadSize(MaxUploadSizeExceededException ex) {
        log.warn("上传内容超过大小限制: {}", ex.getMessage());
        return build(CommonErrorCode.PAYLOAD_TOO_LARGE, CommonErrorCode.PAYLOAD_TOO_LARGE.getMessage());
    }

    /**
     * 处理资源不存在异常。
     *
     * @param ex 资源不存在异常
     * @return HTTP 404 响应
     */
    @ExceptionHandler({NoHandlerFoundException.class, NoResourceFoundException.class})
    public ResponseEntity<Result<Void>> handleNotFound(Exception ex) {
        log.warn("资源不存在: {}", ex.getMessage());
        return build(CommonErrorCode.NOT_FOUND, CommonErrorCode.NOT_FOUND.getMessage());
    }

    /**
     * 处理 Spring MVC 框架抛出的 {@link ErrorResponseException}，统一转换为公共错误码。
     *
     * @param ex 框架响应异常
     * @return 对应 HTTP 状态与错误码的响应
     */
    @ExceptionHandler(ErrorResponseException.class)
    public ResponseEntity<Result<Void>> handleErrorResponse(ErrorResponseException ex) {
        HttpStatus status = HttpStatus.resolve(ex.getStatusCode().value());
        if (status == null) {
            status = HttpStatus.BAD_REQUEST;
        }
        ErrorCode errorCode = mapHttpStatus(status);
        String message = ex.getBody().getDetail() != null && status.is4xxClientError()
                ? ex.getBody().getDetail()
                : errorCode.getMessage();
        log.warn("请求处理失败 status={}, message={}", status.value(), ex.getMessage());
        return build(status, errorCode.getCode(), message);
    }

    /**
     * 处理未捕获的未知异常，只返回通用系统错误提示。
     *
     * @param ex 未知异常
     * @return HTTP 500 响应
     */
    @ExceptionHandler(Exception.class)
    public ResponseEntity<Result<Void>> handleException(Exception ex) {
        log.error("未处理的系统异常", ex);
        return build(CommonErrorCode.INTERNAL_ERROR, CommonErrorCode.INTERNAL_ERROR.getMessage());
    }

    /**
     * 把框架层 HTTP 状态映射为统一公共错误码。
     *
     * @param status HTTP 状态
     * @return 对应的公共错误码
     */
    private ErrorCode mapHttpStatus(HttpStatus status) {
        if (status == HttpStatus.UNAUTHORIZED) {
            return CommonErrorCode.UNAUTHORIZED;
        }
        if (status == HttpStatus.FORBIDDEN) {
            return CommonErrorCode.FORBIDDEN;
        }
        if (status == HttpStatus.NOT_FOUND) {
            return CommonErrorCode.NOT_FOUND;
        }
        if (status == HttpStatus.CONFLICT) {
            return CommonErrorCode.CONFLICT;
        }
        if (status == HttpStatus.GONE) {
            return CommonErrorCode.ASSET_OFFLINE;
        }
        if (status == HttpStatus.TOO_MANY_REQUESTS) {
            return CommonErrorCode.TOO_MANY_REQUESTS;
        }
        if (status == HttpStatus.SERVICE_UNAVAILABLE) {
            return CommonErrorCode.SERVICE_UNAVAILABLE;
        }
        if (status.is5xxServerError()) {
            return CommonErrorCode.INTERNAL_ERROR;
        }
        return CommonErrorCode.PARAM_INVALID;
    }

    /**
     * 格式化字段校验错误，优先使用注解上配置的面向用户的提示。
     *
     * @param error 字段错误
     * @return 校验提示
     */
    private String formatFieldError(FieldError error) {
        String message = error.getDefaultMessage();
        if (message != null && !message.isBlank()) {
            return message;
        }
        return error.getField() + " 不合法";
    }

    /**
     * 格式化约束违反错误（去掉属性路径前缀，仅保留字段名）。
     *
     * @param violation 约束违反信息
     * @return 字段名 + 错误提示
     */
    private String formatViolation(ConstraintViolation<?> violation) {
        String propertyPath = violation.getPropertyPath() != null ? violation.getPropertyPath().toString() : "";
        int lastDot = propertyPath.lastIndexOf('.');
        String field = lastDot >= 0 ? propertyPath.substring(lastDot + 1) : propertyPath;
        return (field.isEmpty() ? "参数" : field) + " " + violation.getMessage();
    }

    /**
     * 组装参数校验失败提示。
     *
     * @param detail 字段错误明细
     * @return 完整提示信息
     */
    private String buildValidationMessage(String detail) {
        return detail.isEmpty() ? CommonErrorCode.PARAM_INVALID.getMessage() : "参数校验失败：" + detail;
    }

    /**
     * 根据公共错误码构造统一错误响应。
     *
     * @param errorCode 错误码
     * @param message   提示信息
     * @return 统一错误响应
     */
    private ResponseEntity<Result<Void>> build(ErrorCode errorCode, String message) {
        return build(errorCode.getHttpStatus(), errorCode.getCode(), message);
    }

    /**
     * 根据 HTTP 状态与错误码构造统一错误响应。
     *
     * @param status  HTTP 状态
     * @param code    业务错误码
     * @param message 提示信息
     * @return 统一错误响应
     */
    private ResponseEntity<Result<Void>> build(HttpStatus status, int code, String message) {
        return ResponseEntity.status(status).body(Result.fail(code, message));
    }
}
