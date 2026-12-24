package com.openjiuwen.distribution.search.index;

import com.openjiuwen.common.error.BizException;
import com.openjiuwen.common.redis.*;
import com.openjiuwen.common.search.AssetIndexChangedEvent;
import com.openjiuwen.common.trace.TraceTaskDecorator;
import jakarta.annotation.PreDestroy;
import lombok.extern.slf4j.Slf4j;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.data.redis.connection.Message;
import org.springframework.data.redis.connection.MessageListener;
import org.springframework.scheduling.annotation.*;
import org.springframework.stereotype.Component;
import org.springframework.transaction.event.*;
import java.nio.charset.StandardCharsets;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicBoolean;

/** 事务提交后入Redis补偿队列；单节点有界工作线程执行，ShedLock协调跨节点，不阻塞业务提交。 */
@Slf4j
@Component
@EnableScheduling
@ConditionalOnProperty(name = {"skillhub.search.enabled", "skillhub.storage.enabled"}, havingValue = "true")
public class IndexMaintenance implements MessageListener {
    private final RedisClient redis;
    private final IndexSnapshotStore snapshots;
    private final AssetIndexBuildService builds;
    private final TraceTaskDecorator traces;
    private final ExecutorService worker = Executors.newSingleThreadExecutor(r -> {
        var thread = new Thread(r, "asset-index-maintenance"); thread.setDaemon(true); return thread;
    });
    private final AtomicBoolean running = new AtomicBoolean();
    private final AtomicBoolean reloadRequested = new AtomicBoolean(true);
    private final Set<String> deferred = ConcurrentHashMap.newKeySet();
    private volatile long lastPoll;
    /** 只注入公共边界；线程池保存在组件内部，不覆盖Boot的applicationTaskExecutor。 */
    public IndexMaintenance(RedisClient redis, IndexSnapshotStore snapshots, AssetIndexBuildService builds, TraceTaskDecorator traces) {
        this.redis = redis; this.snapshots = snapshots; this.builds = builds; this.traces = traces;
    }
    /** 回滚不产生索引任务；无事务的调用视为已经提交。异常不反向更改已提交的业务数据。 */
    @TransactionalEventListener(phase = TransactionPhase.AFTER_COMMIT, fallbackExecution = true)
    public void changed(AssetIndexChangedEvent event) {
        for (String id : event.assetIds()) {
            try { enqueue(id); }
            catch (RuntimeException ex) {
                if (deferred.size() < 1000) deferred.add(id);
                log.error("index event persistence deferred assetId={} type={}; full rebuild is recovery fallback", id, ex.getClass().getSimpleName());
            }
        }
        reloadRequested.set(true);
    }
    /** 唯一member避免确认旧任务时删除同一资产的新事件，队列TTL为七天，失败30秒后继续重试。 */
    private void enqueue(String id) {
        redis.schedule(SearchRedisKeys.PENDING, id + "." + UUID.randomUUID().toString().replace("-", ""), System.currentTimeMillis(), RedisTtl.SEVEN_DAYS);
    }
    /** 广播只作唤醒信号，实际加载Redis中的当前指针，乱序/重复消息不会切换回旧版本。 */
    @Override public void onMessage(Message message, byte[] pattern) {
        if (message.getBody().length <= 256 && new String(message.getBody(), StandardCharsets.UTF_8).startsWith("index/catalog/")) reloadRequested.set(true);
    }
    /** 每秒检查唤醒，三十秒轮询补偿丢失广播；同一时刻至多有一个后台任务，无无界排队。 */
    @Scheduled(fixedDelay = 1000)
    public void tick() {
        if (!reloadRequested.get() && System.currentTimeMillis() - lastPoll < 30000) return;
        if (!running.compareAndSet(false, true)) return;
        try { worker.execute(traces.decorate(() -> {
            try { work(); }
            catch (RuntimeException ex) { log.warn("index maintenance deferred type={}", ex.getClass().getSimpleName()); }
            finally { lastPoll = System.currentTimeMillis(); running.set(false); }
        })); } catch (RejectedExecutionException ex) { running.set(false); }
    }
    /** 冷启动先加载快照，增量幂等重试；异常时不确认任务，Redis成功持久化的任务可跨重启恢复。 */
    void work() {
        reloadRequested.set(false);
        for (String id : List.copyOf(deferred)) { enqueue(id); deferred.remove(id); }
        String current = redis.get(SearchRedisKeys.CURRENT);
        if (current != null) { snapshots.reload(current); redis.expire(SearchRedisKeys.CURRENT, RedisTtl.THIRTY_DAYS); }
        var jobs = redis.due(SearchRedisKeys.PENDING, System.currentTimeMillis(), 100); if (jobs.isEmpty()) return;
        List<String> ids = new ArrayList<>();
        for (String job : jobs) {
            if (!job.matches("[A-Za-z0-9_-]{1,50}\\.[a-f0-9]{32}")) { redis.acknowledge(SearchRedisKeys.PENDING, job); continue; }
            ids.add(job.substring(0, job.indexOf('.')));
        }
        if (ids.isEmpty()) return;
        try {
            // 第一批事件自动建立完整基线，此后按资产增量刷新。
            builds.rebuild(current == null ? new RebuildIndexRequest("full", null) : new RebuildIndexRequest("incremental", ids.stream().distinct().toList()));
            for (String job : jobs) redis.acknowledge(SearchRedisKeys.PENDING, job);
        } catch (RuntimeException ex) {
            for (String job : jobs) redis.schedule(SearchRedisKeys.PENDING, job, System.currentTimeMillis() + 30000, RedisTtl.SEVEN_DAYS);
            log.warn("index event retry scheduled count={} code={}", ids.size(), ex instanceof BizException biz ? biz.getCode() : 10009);
        }
    }
    /** 停止后台提交，已持久化但未确认的任务交给其他节点或下一次启动。 */
    @PreDestroy public void close() { worker.shutdownNow(); }
}
