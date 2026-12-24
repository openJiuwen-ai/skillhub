package com.openjiuwen.common.trace;

import com.openjiuwen.common.constant.HeaderConstants;
import jakarta.servlet.FilterChain;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.slf4j.MDC;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;

import java.util.concurrent.atomic.AtomicReference;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * traceId 过滤器与异步上下文传递测试。
 */
class TraceIdFilterTest {

    @AfterEach
    void clearMdc() {
        MDC.clear();
    }

    @Test
    void shouldGenerateTraceIdAndCleanMdcAfterRequest() throws Exception {
        MockHttpServletRequest request = new MockHttpServletRequest("GET", "/api/test");
        MockHttpServletResponse response = new MockHttpServletResponse();
        AtomicReference<String> traceIdInChain = new AtomicReference<>();
        FilterChain chain = (req, res) -> traceIdInChain.set(MDC.get(TraceConstants.MDC_KEY));

        new TraceIdFilter().doFilter(request, response, chain);

        String header = response.getHeader(HeaderConstants.TRACE_ID);
        assertThat(header).hasSize(32).matches("[0-9a-f]{32}");
        assertThat(traceIdInChain.get()).isEqualTo(header);
        assertThat(MDC.get(TraceConstants.MDC_KEY)).isNull();
    }

    @Test
    void shouldReuseValidIncomingTraceId() {
        assertThat(TraceIdFilter.resolveTraceId("client-trace-123")).isEqualTo("client-trace-123");
    }

    @Test
    void shouldRejectInvalidIncomingTraceId() {
        assertThat(TraceIdFilter.resolveTraceId("short")).hasSize(32);
        assertThat(TraceIdFilter.resolveTraceId("invalid trace id with space")).hasSize(32);
        assertThat(TraceIdFilter.resolveTraceId(null)).hasSize(32);
    }

    @Test
    void shouldCleanMdcWhenChainThrows() {
        MockHttpServletRequest request = new MockHttpServletRequest("GET", "/api/test");
        MockHttpServletResponse response = new MockHttpServletResponse();
        FilterChain chain = (req, res) -> {
            throw new IllegalStateException("boom");
        };

        assertThatThrownBy(() -> new TraceIdFilter().doFilter(request, response, chain))
                .isInstanceOf(IllegalStateException.class);
        assertThat(MDC.get(TraceConstants.MDC_KEY)).isNull();
    }

    @Test
    void shouldPropagateMdcToDecoratedTask() {
        MDC.put(TraceConstants.MDC_KEY, "async-trace-123");
        TraceTaskDecorator decorator = new TraceTaskDecorator();
        AtomicReference<String> captured = new AtomicReference<>();
        Runnable decorated = decorator.decorate(() -> captured.set(MDC.get(TraceConstants.MDC_KEY)));

        MDC.clear();
        decorated.run();

        assertThat(captured.get()).isEqualTo("async-trace-123");
        assertThat(MDC.get(TraceConstants.MDC_KEY)).isNull();
    }
}
