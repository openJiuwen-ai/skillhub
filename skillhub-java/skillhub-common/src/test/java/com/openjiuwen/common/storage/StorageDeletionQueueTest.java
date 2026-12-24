package com.openjiuwen.common.storage;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.openjiuwen.common.error.BizException;
import com.openjiuwen.common.redis.RedisClient;
import org.junit.jupiter.api.Test;
import java.time.*;
import static org.assertj.core.api.Assertions.*;
import static org.mockito.BDDMockito.*;

/** 延迟清理登记契约：至少七天、路径受限、故障不假成功、同对象后续保护期不能被旧任务缩短。 */
class StorageDeletionQueueTest {
    private final RedisClient redis = mock(RedisClient.class);
    private final StorageDeletionQueue queue = new StorageDeletionQueue(redis, new ObjectMapper());

    /** 旧任务及保护期继续使用原Redis键；迁移常量不能意外新建队列或绕过原对象锁。 */
    @Test void queueRetentionAndLockKeepExistingRedisKeys() {
        String path = "pkg/a/1.0.0/package.zip";
        String hash = "25e82f6e6dba0696bbf56f7135742a0cc9f45fbc1f4af6297f953ac2fedce627";
        Instant now = Instant.parse("2026-12-20T00:00:00Z");
        long deadline = now.plus(Duration.ofDays(7)).toEpochMilli();
        given(redis.extendDeadline(anyString(), anyLong(), any())).willReturn(deadline);
        queue.enqueue(path, now);
        then(redis).should().extendDeadline("skillhub:common:storage:hold:" + hash, deadline, Duration.ofDays(30));
        then(redis).should().schedule(eq("skillhub:common:storage:deletions"), anyString(), eq(deadline), eq(Duration.ofDays(30)));
        var ticket = new StorageDeletionQueue.Ticket("existing-ticket", path, deadline);
        given(redis.setIfAbsent(anyString(), anyString(), any())).willReturn(true);
        assertThat(queue.acquire(ticket, "owner")).isTrue();
        queue.release(ticket, "owner");
        then(redis).should().setIfAbsent("skillhub:lock:storage-delete-" + hash, "owner", Duration.ofMinutes(5));
        then(redis).should().deleteIfValue("skillhub:lock:storage-delete-" + hash, "owner");
    }

    /** Redis确认后才返回登记成功，任务携带实际隔离路径及七天保护时间。 */
    @Test void enqueueRetainsObjectsForSevenDays() {
        given(redis.extendDeadline(anyString(), anyLong(), any())).willAnswer(call -> call.getArgument(1));
        Instant now = Instant.parse("2026-12-20T00:00:00Z");
        assertThat(queue.enqueue("pkg/a/1.0.0/package.zip", now)).isEqualTo(now.plus(Duration.ofDays(7)));
        then(redis).should().schedule(anyString(), argThat(member -> {
            var ticket = queue.decode(member);
            return ticket.packageKey().equals("pkg/a/1.0.0/package.zip") && ticket.notBefore() == now.plus(Duration.ofDays(7)).toEpochMilli();
        }), eq(now.plus(Duration.ofDays(7)).toEpochMilli()), eq(Duration.ofDays(30)));
    }

    /** Redis连接或任务写入未确认，删除编排应收到503并回滚数据库。 */
    @Test void redisFailureIsNotReportedAsScheduled() {
        given(redis.extendDeadline(anyString(), anyLong(), any())).willThrow(new IllegalStateException("offline"));
        assertThatThrownBy(() -> queue.enqueue("pkg/a/1.0.0/package.zip", Instant.now()))
                .isInstanceOfSatisfying(BizException.class, e -> assertThat(e.getCode()).isEqualTo(10009));
        reset(redis);
        given(redis.extendDeadline(anyString(), anyLong(), any())).willAnswer(call -> call.getArgument(1));
        willThrow(new IllegalStateException("queue write lost")).given(redis).schedule(anyString(), anyString(), anyLong(), any());
        assertThatThrownBy(() -> queue.enqueue("pkg/a/1.0.0/package.zip", Instant.now()))
                .isInstanceOfSatisfying(BizException.class, e -> assertThat(e.getCode()).isEqualTo(10009));
    }

    /** 队列不允许对索引、导出、图标单独入队或路径穿越执行删除。 */
    @Test void invalidPathsCannotEnterQueue() {
        for (String key : new String[]{"index/a/b/manifest.json", "pkg/a/1.0.0/icon.png", "pkg/a/../package.zip", "pkg/a/1.0.0/other/package.zip"}) {
            assertThatThrownBy(() -> queue.enqueue(key, Instant.now())).isInstanceOf(BizException.class);
        }
        then(redis).shouldHaveNoInteractions();
    }

    /** GC发现无引用旧对象仍从观察时点等待七天，不立即删除八天前创建的对象。 */
    @Test void orphanObservationUsesExistingRetentionDeadline() {
        Instant now = Instant.parse("2026-12-20T00:00:00Z"); long deadline = now.plus(Duration.ofDays(7)).toEpochMilli();
        given(redis.get(anyString())).willReturn(Long.toString(deadline));
        queue.observeOrphan("pkg/a/1.0.0/package.zip", now);
        then(redis).should().setIfAbsent(anyString(), eq(Long.toString(deadline)), eq(Duration.ofDays(30)));
        then(redis).should().schedule(anyString(), anyString(), eq(deadline), eq(Duration.ofDays(30)));
    }

    /** 同一对象的新删除延长保护后，旧任务也必须遵守新截止时间。 */
    @Test void oldTicketCannotShortenNewRetention() {
        var ticket = new StorageDeletionQueue.Ticket("old", "pkg/a/1.0.0/package.zip", 1000);
        given(redis.get(anyString())).willReturn("5000");
        assertThat(queue.retainedUntil(ticket)).isEqualTo(5000);
    }
}
