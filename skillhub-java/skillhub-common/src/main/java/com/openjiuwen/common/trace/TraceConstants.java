package com.openjiuwen.common.trace;

/**
 * 链路追踪常量。
 */
public final class TraceConstants {

    /** MDC / Log4j2 ThreadContext 中的键名，对应 log4j2.xml 中的 %X{traceId} */
    public static final String MDC_KEY = "traceId";

    /** 工具类禁止实例化。 */
    private TraceConstants() {
    }
}
