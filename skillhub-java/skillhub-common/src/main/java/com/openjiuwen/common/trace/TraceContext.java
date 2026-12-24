package com.openjiuwen.common.trace;

import org.slf4j.MDC;

/**
 * traceId 上下文工具。
 *
 * <p>Web 请求由 {@link TraceIdFilter} 写入 MDC；异步线程需要显式携带上下文时，
 * 可使用 {@link TraceTaskDecorator} 或本工具类的 {@link #callWithTraceId(String, java.util.function.Supplier)}。
 */
public final class TraceContext {

    /** 工具类禁止实例化。 */
    private TraceContext() {
    }

    /**
     * 获取当前线程的 traceId，不存在时返回 null。
     */
    public static String currentTraceId() {
        return MDC.get(TraceConstants.MDC_KEY);
    }

    /**
     * 在当前线程设置 traceId。
     */
    public static void put(String traceId) {
        if (traceId != null && !traceId.isBlank()) {
            MDC.put(TraceConstants.MDC_KEY, traceId);
        }
    }

    /**
     * 清理当前线程的 traceId。
     */
    public static void clear() {
        MDC.remove(TraceConstants.MDC_KEY);
    }

    /**
     * 在指定 traceId 的 MDC 上下文中执行有返回值的任务，执行完毕后恢复原上下文。
     */
    public static <T> T callWithTraceId(String traceId, java.util.function.Supplier<T> supplier) {
        String previous = currentTraceId();
        try {
            put(traceId);
            return supplier.get();
        } finally {
            if (previous != null) {
                put(previous);
            } else {
                clear();
            }
        }
    }
}
