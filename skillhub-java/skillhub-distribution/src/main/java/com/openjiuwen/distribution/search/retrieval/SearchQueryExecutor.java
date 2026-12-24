package com.openjiuwen.distribution.search.retrieval;

import com.openjiuwen.distribution.search.config.SearchProperties;
import com.openjiuwen.common.trace.TraceTaskDecorator;
import jakarta.annotation.PreDestroy;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Component;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Supplier;

/** 检索专用有界线程池，复用公共trace装饰器；不替代Boot的applicationTaskExecutor。 */
@Component
@ConditionalOnProperty(name = "skillhub.search.enabled", havingValue = "true")
public class SearchQueryExecutor implements AutoCloseable {
    private final ThreadPoolExecutor pool;
    private final TraceTaskDecorator traces;
    /** 排队容量有上限，饱和时由召回层降级，不在请求线程执行慢依赖。 */
    public SearchQueryExecutor(SearchProperties properties, TraceTaskDecorator traces) {
        this.traces = traces; var sequence = new AtomicInteger();
        pool = new ThreadPoolExecutor(properties.getQueryThreads(), properties.getQueryThreads(), 60, TimeUnit.SECONDS,
                new ArrayBlockingQueue<>(properties.getQueryQueueCapacity()), task -> {
                    var thread = new Thread(task, "search-recall-" + sequence.incrementAndGet()); thread.setDaemon(true); return thread;
                }, new ThreadPoolExecutor.AbortPolicy());
        pool.allowCoreThreadTimeOut(true);
    }
    /** 包装上下文后提交，异常和超时由上层统一处理。 */
    public <T> Future<T> submit(Supplier<T> work) {
        var task = new FutureTask<T>(work::get); pool.execute(traces.decorate(task)); return task;
    }
    /** 请求结束取消未完成任务，模型HTTP调用及gRPC阻塞调用均可接收中断。 */
    public void cancel(Future<?> task) { if (task != null && !task.isDone()) task.cancel(true); }
    /** 关闭后排队任务不再执行，工作线程接收中断。 */
    @Override @PreDestroy public void close() { pool.shutdownNow(); }
}
