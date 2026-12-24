package com.openjiuwen.distribution.search.index;

import com.openjiuwen.common.error.*;
import com.openjiuwen.common.redis.*;
import com.openjiuwen.common.search.AssetIndexChangedEvent;
import com.openjiuwen.common.trace.TraceTaskDecorator;
import org.junit.jupiter.api.*;
import org.springframework.context.annotation.AnnotationConfigApplicationContext;
import org.springframework.transaction.event.TransactionalEventListenerFactory;
import org.springframework.transaction.support.*;
import java.util.Set;
import static org.mockito.BDDMockito.*;

/** 事务事件、重试及唯一任务确认测试；没有真实Redis连接，也不启动后台定时器。 */
class IndexMaintenanceTest {
    private final RedisClient redis = mock(RedisClient.class);
    private final IndexSnapshotStore snapshots = mock(IndexSnapshotStore.class);
    private final AssetIndexBuildService builds = mock(AssetIndexBuildService.class);
    private final IndexMaintenance maintenance = new IndexMaintenance(redis, snapshots, builds, new TraceTaskDecorator());
    private final String job = "a." + "a".repeat(32);
    /** 关闭测试拥有的工作线程。 */
    @AfterEach void close() { maintenance.close(); }
    @Test @DisplayName("构建失败延后重试而不确认任务，后续成功才确认对应唯一事件")
    void retriesWithoutLosingEvents() {
        given(redis.get(SearchRedisKeys.CURRENT)).willReturn("index/catalog/" + "a".repeat(32) + "/manifest.json");
        given(redis.due(eq(SearchRedisKeys.PENDING), anyLong(), eq(100))).willReturn(Set.of(job));
        given(builds.rebuild(any())).willThrow(new BizException(CommonErrorCode.SERVICE_UNAVAILABLE)); maintenance.work();
        then(redis).should(never()).acknowledge(anyString(), anyString());
        then(redis).should().schedule(eq(SearchRedisKeys.PENDING), eq(job), anyLong(), eq(RedisTtl.SEVEN_DAYS));
        willReturn(new IndexBuildResult("a", "incremental", 1, 1, 0, 0, "test", 768)).given(builds).rebuild(any());
        maintenance.work(); then(redis).should().acknowledge(SearchRedisKeys.PENDING, job);
    }
    @Test @DisplayName("事件在提交后入队，事务回滚不会产生索引任务")
    void onlyEnqueuesCommittedChanges() {
        try (var context = new AnnotationConfigApplicationContext()) {
            context.getBeanFactory().registerSingleton("maintenance", maintenance);
            context.registerBean(TransactionalEventListenerFactory.class); context.refresh();
            for (int outcome : new int[]{TransactionSynchronization.STATUS_ROLLED_BACK, TransactionSynchronization.STATUS_COMMITTED}) {
                TransactionSynchronizationManager.initSynchronization(); TransactionSynchronizationManager.setActualTransactionActive(true);
                try {
                    context.publishEvent(new AssetIndexChangedEvent(java.util.List.of("a")));
                    then(redis).shouldHaveNoInteractions(); TransactionSynchronizationUtils.triggerAfterCompletion(outcome);
                } finally { TransactionSynchronizationManager.clearSynchronization(); TransactionSynchronizationManager.setActualTransactionActive(false); }
            }
            then(redis).should().schedule(eq(SearchRedisKeys.PENDING), startsWith("a."), anyLong(), eq(RedisTtl.SEVEN_DAYS));
        }
    }
}
