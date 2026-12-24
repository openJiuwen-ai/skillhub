package com.openjiuwen.common.constant;

/**
 * 请求 / 响应头常量。
 */
public final class HeaderConstants {

    /** 登录令牌请求头 */
    public static final String AUTHORIZATION = "Authorization";

    /** Bearer 令牌前缀 */
    public static final String BEARER_PREFIX = "Bearer ";

    /** 群组访问密钥请求头（可选，等价于 Authorization: Bearer skh_u_...） */
    public static final String GROUP_KEY = "X-Group-Key";

    /** 群组访问密钥兼容请求头（兼容旧数据流约定） */
    public static final String SYSTEM_TOKEN = "X-System-Token";

    /** 链路追踪请求头 / 响应头 */
    public static final String TRACE_ID = "X-Trace-Id";

    /** 工具类禁止实例化。 */
    private HeaderConstants() {
    }
}
