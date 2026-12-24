package com.openjiuwen.governance.job;

import com.openjiuwen.common.data.service.MarketAssetVersionsService;
import com.openjiuwen.common.storage.*;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.*;
import org.mockito.junit.jupiter.MockitoExtension;
import java.time.Instant;
import java.util.Set;
import static org.mockito.BDDMockito.*;

/** 七天到期消费、引用保护及失败重试；传输均为替身，不删除真实MinIO对象。 */
@ExtendWith(MockitoExtension.class)
class StorageDeletionJobTest {
    @Mock StorageDeletionQueue queue;
    @Mock StorageService storage;
    @Mock MarketAssetVersionsService versions;
    @InjectMocks StorageDeletionJob job;
    private final Instant now = Instant.parse("2026-12-27T00:00:00Z");
    private final StorageDeletionQueue.Ticket ticket = new StorageDeletionQueue.Ticket("t", "pkg/a/1.0.0/package.zip", now.toEpochMilli());

    /** 只提供到期项，不依赖实际时间等待。 */
    @BeforeEach void setup() {
        given(queue.due(now)).willReturn(Set.of("member")); given(queue.decode("member")).willReturn(ticket);
        given(queue.acquire(eq(ticket), anyString())).willReturn(true);
    }

    /** 到期且无引用才删除包及同目录图标，成功确认任务并释放租约。 */
    @Test void deletesOnlyAfterDeadlineAndWithoutReferences() {
        given(queue.retainedUntil(ticket)).willReturn(now.toEpochMilli());
        job.cleanAt(now);
        then(storage).should().delete(ticket.packageKey()); then(storage).should().delete("pkg/a/1.0.0/icon.png");
        then(queue).should().acknowledge("member"); then(queue).should().release(eq(ticket), anyString());
    }

    /** 回滚或对象重新被引用时保留对象，并消除已经不需要的旧清理任务。 */
    @Test void rollbackOrNewReferenceProtectsObjects() {
        given(queue.retainedUntil(ticket)).willReturn(now.toEpochMilli()); given(versions.count(any())).willReturn(1L);
        job.cleanAt(now); then(storage).shouldHaveNoInteractions(); then(queue).should().acknowledge("member");
    }

    /** 提前到期或后续操作延长保护期时不得触碰对象。 */
    @Test void longerRetentionReschedulesInsteadOfDeleting() {
        given(queue.retainedUntil(ticket)).willReturn(now.plusSeconds(60).toEpochMilli());
        job.cleanAt(now); then(storage).shouldHaveNoInteractions(); then(versions).shouldHaveNoInteractions();
        then(queue).should().retry("member", now.plusSeconds(60)); then(queue).should(never()).acknowledge(anyString());
    }

    /** 图标删除失败时保留原任务；下次重复删除已不存在的ZIP仍可完成。 */
    @Test void storageFailureKeepsTaskForRetry() {
        given(queue.retainedUntil(ticket)).willReturn(now.toEpochMilli());
        willThrow(new IllegalStateException("storage unavailable")).given(storage).delete("pkg/a/1.0.0/icon.png");
        job.cleanAt(now); then(queue).should().retry("member", now.plusSeconds(60));
        then(queue).should(never()).acknowledge(anyString()); then(queue).should().release(eq(ticket), anyString());
    }

    /** 被其他节点占用的同路径任务不抢锁，不读取或删除对象。 */
    @Test void anotherNodeOwnsLease() {
        reset(queue);
        given(queue.due(now)).willReturn(Set.of("member")); given(queue.decode("member")).willReturn(ticket);
        given(queue.acquire(eq(ticket), anyString())).willReturn(false);
        job.cleanAt(now); then(storage).shouldHaveNoInteractions(); then(versions).shouldHaveNoInteractions();
        then(queue).should(never()).release(any(), anyString());
    }

    /** 非法任务不能永久占据前50项阻塞正常清理，也不能触碰非资产路径。 */
    @Test void malformedTaskDoesNotBlockQueue() {
        reset(queue);
        given(queue.due(now)).willReturn(Set.of("bad")); given(queue.decode("bad")).willThrow(new IllegalArgumentException("invalid"));
        job.cleanAt(now); then(queue).should().acknowledge("bad"); then(storage).shouldHaveNoInteractions();
    }
}
