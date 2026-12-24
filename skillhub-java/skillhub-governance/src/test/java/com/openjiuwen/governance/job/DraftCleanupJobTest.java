package com.openjiuwen.governance.job;

import com.openjiuwen.common.constant.TimeConstants;
import com.openjiuwen.common.publication.DraftCleanupRequestedEvent;
import com.openjiuwen.common.redis.RedisClient;
import org.junit.jupiter.api.Test;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.scheduling.annotation.Scheduled;

import java.time.LocalDateTime;

import static org.assertj.core.api.Assertions.*;
import static org.mockito.BDDMockito.*;

/** 调度器集群互斥及固定截止时间测试，不执行实际资产删除。 */
class DraftCleanupJobTest {
    private final RedisClient redis = mock(RedisClient.class);
    private final ApplicationEventPublisher events = mock(ApplicationEventPublisher.class);
    private final DraftCleanupProperties properties = new DraftCleanupProperties();
    private final DraftCleanupJob job = new DraftCleanupJob(redis, events, properties);

    /** 只有持锁节点发布同步事件，释放时必须使用同一拥有者，事件截止时间为整轮固定30天前。 */
    @Test void publishesFixedCutoffAndReleasesOwnLease() {
        given(redis.setIfAbsent(eq(DraftCleanupRequestedEvent.LOCK_KEY), anyString(), eq(DraftCleanupRequestedEvent.LEASE))).willReturn(true);
        var earliest = LocalDateTime.now(TimeConstants.ZONE).minusDays(30);
        job.clean();
        var captor = org.mockito.ArgumentCaptor.forClass(DraftCleanupRequestedEvent.class);
        then(events).should().publishEvent(captor.capture());
        var event = captor.getValue();
        assertThat(event.cutoff()).isBetween(earliest, LocalDateTime.now(TimeConstants.ZONE).minusDays(30));
        assertThat(event.batchSize()).isEqualTo(100);
        then(redis).should().deleteIfValue(DraftCleanupRequestedEvent.LOCK_KEY, event.lockOwner());
    }

    /** 其他节点正在执行时不触发业务，也不释放其他节点的锁。 */
    @Test void busyLeaseSkipsRun() {
        job.clean(); then(events).shouldHaveNoInteractions();
        then(redis).should(never()).deleteIfValue(anyString(), anyString());
    }

    /** 获取Redis锁失败时只告警，不允许绕过互斥执行删除。 */
    @Test void lockFailureDoesNotTriggerBusiness() {
        given(redis.setIfAbsent(anyString(), anyString(), any())).willThrow(new IllegalStateException("Redis unavailable"));
        assertThatCode(job::clean).doesNotThrowAnyException(); then(events).shouldHaveNoInteractions();
        then(redis).should(never()).deleteIfValue(anyString(), anyString());
    }

    /** 同步监听器中断后仍释放自己持有的租约，下一次每日任务可以重试。 */
    @Test void listenerFailureStillReleasesLease() {
        given(redis.setIfAbsent(anyString(), anyString(), any())).willReturn(true);
        willThrow(new IllegalStateException("scan interrupted")).given(events).publishEvent(any(DraftCleanupRequestedEvent.class));
        assertThatCode(job::clean).doesNotThrowAnyException();
        then(redis).should().deleteIfValue(eq(DraftCleanupRequestedEvent.LOCK_KEY), anyString());
    }

    /** 默认开启，每日03:30按北京时间触发；cron可用既定环境配置覆盖。 */
    @Test void scheduleAndDefaultsAreExplicit() throws Exception {
        assertThat(properties.isEnabled()).isTrue(); assertThat(properties.getCron()).isEqualTo("0 30 3 * * *");
        var schedule = DraftCleanupJob.class.getMethod("clean").getAnnotation(Scheduled.class);
        assertThat(schedule.zone()).isEqualTo("Asia/Shanghai");
        assertThat(schedule.cron()).isEqualTo("${skillhub.draft-cleanup.cron:0 30 3 * * *}");
    }
}
