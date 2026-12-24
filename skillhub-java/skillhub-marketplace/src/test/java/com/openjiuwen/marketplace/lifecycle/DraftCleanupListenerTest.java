package com.openjiuwen.marketplace.lifecycle;

import com.openjiuwen.common.data.service.MarketAssetVersionsService;
import com.openjiuwen.common.error.*;
import com.openjiuwen.common.publication.DraftCleanupRequestedEvent;
import com.openjiuwen.common.redis.RedisClient;
import org.junit.jupiter.api.Test;

import java.time.LocalDateTime;
import java.util.List;

import static org.assertj.core.api.Assertions.*;
import static org.mockito.BDDMockito.*;

/** 分批事件处理、租约丢失及逐条失败隔离测试，实际删除事务由VersionDeleteDatabaseTest验证。 */
class DraftCleanupListenerTest {
    private final MarketAssetVersionsService versions = mock(MarketAssetVersionsService.class);
    private final VersionDeleteService deletion = mock(VersionDeleteService.class);
    private final RedisClient redis = mock(RedisClient.class);
    private final DraftCleanupListener listener = new DraftCleanupListener(versions, deletion, redis);
    private final DraftCleanupRequestedEvent request = new DraftCleanupRequestedEvent(LocalDateTime.of(2026,1,1,0,0), 1, "lease");

    /** 完成后的版本ID作为下批游标；失败记录不重复扫描，不妨碍后续候选处理。 */
    @Test void advancesCursorPastFailureAndSuccess() {
        given(redis.renewIfValue(anyString(), anyString(), any())).willReturn(true);
        given(versions.findExpiredDraftIds(null, request.cutoff(), 1)).willReturn(List.of("a"));
        given(versions.findExpiredDraftIds("a", request.cutoff(), 1)).willReturn(List.of("b"));
        given(versions.findExpiredDraftIds("b", request.cutoff(), 1)).willReturn(List.of());
        given(deletion.deleteExpiredDraft(eq("a"), any(), any())).willThrow(new BizException(CommonErrorCode.SERVICE_UNAVAILABLE));
        given(deletion.deleteExpiredDraft(eq("b"), any(), any())).willReturn(true);
        listener.clean(request);
        then(deletion).should().deleteExpiredDraft(eq("b"), eq(request.cutoff()), any());
        then(versions).should(times(3)).findExpiredDraftIds(any(), any(), eq(1));
    }

    /** 初次续租失败不读数据库、不删除记录，也不能重新获取已丢失的租约。 */
    @Test void lostLeaseStopsBeforeReadingOrDeleting() {
        assertThatThrownBy(() -> listener.clean(request)).isInstanceOf(BizException.class);
        then(versions).shouldHaveNoInteractions(); then(deletion).shouldHaveNoInteractions();
        then(redis).should(never()).setIfAbsent(anyString(), anyString(), any());
    }

    /** 读完候选后Redis故障时停止，不能把租约故障当作单条错误继续删除。 */
    @Test void redisFailureBetweenScanAndDeleteStopsRun() {
        given(redis.renewIfValue(anyString(), anyString(), any())).willReturn(true).willThrow(new IllegalStateException("Redis unavailable"));
        given(versions.findExpiredDraftIds(null, request.cutoff(), 1)).willReturn(List.of("a"));
        assertThatThrownBy(() -> listener.clean(request)).isInstanceOf(IllegalStateException.class);
        then(deletion).shouldHaveNoInteractions();
    }

    /** 候选已经变化或出现未知单条故障时继续下一条；短页结束后不再次扫描全表。 */
    @Test void skippedAndUnexpectedFailureDoNotStopRemainingCandidates() {
        var run = new DraftCleanupRequestedEvent(request.cutoff(), 3, "lease");
        given(redis.renewIfValue(anyString(), anyString(), any())).willReturn(true);
        given(versions.findExpiredDraftIds(null, run.cutoff(), 3)).willReturn(List.of("a", "b"));
        given(deletion.deleteExpiredDraft(eq("a"), any(), any())).willThrow(new IllegalStateException("single row failed"));
        given(deletion.deleteExpiredDraft(eq("b"), any(), any())).willReturn(false);
        listener.clean(run);
        then(deletion).should().deleteExpiredDraft(eq("b"), any(), any());
        then(versions).should(times(1)).findExpiredDraftIds(any(), any(), anyInt());
    }
}
