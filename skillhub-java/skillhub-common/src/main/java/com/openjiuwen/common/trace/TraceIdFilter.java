package com.openjiuwen.common.trace;

import com.openjiuwen.common.constant.HeaderConstants;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.slf4j.MDC;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.lang.NonNull;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;

import java.io.IOException;
import java.util.UUID;
import java.util.regex.Pattern;

/**
 * 请求链路追踪过滤器。
 *
 * <p>优先复用请求头 {@code X-Trace-Id} 中合法的 traceId，否则生成 32 位十六进制 ID；
 * 写入 MDC 供日志输出，并通过响应头返回给调用方。请求结束后清理 MDC，避免线程复用造成串号。
 */
@Component
@Order(Ordered.HIGHEST_PRECEDENCE)
public class TraceIdFilter extends OncePerRequestFilter {

    /** 合法 traceId：8-64 位字母、数字、下划线或连字符 */
    private static final Pattern TRACE_ID_PATTERN = Pattern.compile("^[A-Za-z0-9_-]{8,64}$");

    /**
     * 解析或生成 traceId，写入 MDC 与响应头，并在请求结束时清理 MDC。
     *
     * @param request     请求
     * @param response    响应
     * @param filterChain 过滤器链
     */
    @Override
    protected void doFilterInternal(@NonNull HttpServletRequest request, @NonNull HttpServletResponse response,
                                    @NonNull FilterChain filterChain) throws ServletException, IOException {
        String traceId = resolveTraceId(request.getHeader(HeaderConstants.TRACE_ID));
        MDC.put(TraceConstants.MDC_KEY, traceId);
        response.setHeader(HeaderConstants.TRACE_ID, traceId);
        try {
            filterChain.doFilter(request, response);
        } finally {
            MDC.remove(TraceConstants.MDC_KEY);
        }
    }

    /**
     * 解析请求头中的 traceId，不合法时生成新的 traceId。
     */
    public static String resolveTraceId(String headerValue) {
        if (headerValue != null) {
            String candidate = headerValue.trim();
            if (TRACE_ID_PATTERN.matcher(candidate).matches()) {
                return candidate;
            }
        }
        return generateTraceId();
    }

    /**
     * 生成 32 位十六进制 traceId。
     */
    public static String generateTraceId() {
        return UUID.randomUUID().toString().replace("-", "");
    }
}
