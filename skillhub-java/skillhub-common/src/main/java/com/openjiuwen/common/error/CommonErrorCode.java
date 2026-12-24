package com.openjiuwen.common.error;

import lombok.Getter;
import org.springframework.http.HttpStatus;

/**
 * 通用错误码。
 *
 * <p>成功固定为 200；业务错误码使用 10001-10026 并映射对应的 HTTP 状态码；
 * 4xx/5xx 通用传输错误保留与 HTTP 状态码一致的编号。
 */
@Getter
public enum CommonErrorCode implements ErrorCode {

    /** 成功 */
    SUCCESS(200, "成功", HttpStatus.OK),

    /** 参数校验失败 */
    PARAM_INVALID(10001, "参数校验失败", HttpStatus.BAD_REQUEST),

    /** 未登录 / 令牌无效 */
    UNAUTHORIZED(10002, "未登录或令牌无效", HttpStatus.UNAUTHORIZED),

    /** 无权限 */
    FORBIDDEN(10003, "无权限", HttpStatus.FORBIDDEN),

    /** 不存在 / 不泄露 */
    NOT_FOUND(10004, "不存在", HttpStatus.NOT_FOUND),

    /** 唯一键冲突 */
    CONFLICT(10005, "唯一键冲突", HttpStatus.CONFLICT),

    /** 业务校验失败 */
    BUSINESS_ERROR(10006, "业务校验失败", HttpStatus.UNPROCESSABLE_ENTITY),

    /** 限流 */
    TOO_MANY_REQUESTS(10007, "请求过于频繁，请稍后重试", HttpStatus.TOO_MANY_REQUESTS),

    /** 系统错误 */
    INTERNAL_ERROR(10008, "系统错误", HttpStatus.INTERNAL_SERVER_ERROR),

    /** 依赖不可用 */
    SERVICE_UNAVAILABLE(10009, "依赖不可用", HttpStatus.SERVICE_UNAVAILABLE),

    /** 版本已存在 */
    VERSION_EXISTS(10010, "版本已存在", HttpStatus.CONFLICT),

    /** 资产已下架 */
    ASSET_OFFLINE(10012, "资产已下架", HttpStatus.GONE),

    /** 密钥失效 */
    KEY_INVALID(10013, "密钥失效", HttpStatus.UNAUTHORIZED),

    /** 包结构失败 */
    PACKAGE_STRUCTURE_INVALID(10014, "包结构校验失败", HttpStatus.UNPROCESSABLE_ENTITY),

    /** 群组类型非法 */
    GROUP_TYPE_INVALID(10020, "群组类型非法", HttpStatus.BAD_REQUEST),

    /** 群组密钥非法 */
    GROUP_KEY_INVALID(10021, "群组密钥非法", HttpStatus.UNAUTHORIZED),

    /** 密钥成员关系失效 */
    KEY_MEMBER_RELATION_INVALID(10023, "密钥成员关系失效", HttpStatus.UNAUTHORIZED),

    /** 授权版本未过审 */
    AUTHORIZED_VERSION_NOT_APPROVED(10026, "授权版本未过审", HttpStatus.UNPROCESSABLE_ENTITY),

    /** 请求方法不支持（框架通用） */
    METHOD_NOT_ALLOWED(405, "请求方法不支持", HttpStatus.METHOD_NOT_ALLOWED),

    /** 请求内容过大（框架通用） */
    PAYLOAD_TOO_LARGE(413, "请求内容超过大小限制", HttpStatus.PAYLOAD_TOO_LARGE),

    /** 请求媒体类型不支持（框架通用） */
    UNSUPPORTED_MEDIA_TYPE(415, "不支持的请求媒体类型", HttpStatus.UNSUPPORTED_MEDIA_TYPE);

    /** 错误码 */
    private final int code;

    /** 默认提示信息 */
    private final String message;

    /** 对应的 HTTP 状态码 */
    private final HttpStatus httpStatus;

    /**
     * 构造错误码枚举。
     *
     * @param code       错误码
     * @param message    默认提示信息
     * @param httpStatus 对应的 HTTP 状态码
     */
    CommonErrorCode(int code, String message, HttpStatus httpStatus) {
        this.code = code;
        this.message = message;
        this.httpStatus = httpStatus;
    }
}
