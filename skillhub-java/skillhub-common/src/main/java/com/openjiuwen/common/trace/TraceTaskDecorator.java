package com.openjiuwen.common.trace;

import org.slf4j.MDC;
import org.springframework.core.task.TaskDecorator;
import org.springframework.lang.NonNull;
import org.springframework.stereotype.Component;

import java.util.Map;

/**
 * Spring 任务装饰器：把提交任务时的 MDC 上下文（含 traceId）传递到异步线程，
 * 执行结束后恢复线程原有上下文。Spring Boot 自动配置或公共配置补回的 applicationTaskExecutor
 * 会自动使用该装饰器。
 */
@Component
public class TraceTaskDecorator implements TaskDecorator {

    /**
     * 包装异步任务，在任务执行线程中恢复提交时的 MDC 上下文，执行后还原原上下文。
     *
     * @param runnable 原始任务
     * @return 携带 MDC 上下文的包装任务
     */
    @Override
    @NonNull
    public Runnable decorate(@NonNull Runnable runnable) {
        Map<String, String> contextMap = MDC.getCopyOfContextMap();
        return () -> {
            Map<String, String> previous = MDC.getCopyOfContextMap();
            try {
                if (contextMap != null) {
                    MDC.setContextMap(contextMap);
                } else {
                    MDC.clear();
                }
                runnable.run();
            } finally {
                if (previous != null) {
                    MDC.setContextMap(previous);
                } else {
                    MDC.clear();
                }
            }
        };
    }
}
