package com.openjiuwen.marketplace.lifecycle;

import com.openjiuwen.common.constant.PaginationConstants;
import com.openjiuwen.common.data.service.MarketAssetVersionsService;
import com.openjiuwen.common.error.BizException;
import com.openjiuwen.common.error.CommonErrorCode;
import com.openjiuwen.common.publication.DraftCleanupRequestedEvent;
import com.openjiuwen.common.redis.RedisClient;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.event.EventListener;
import org.springframework.stereotype.Component;

import java.time.Instant;
import java.util.Objects;

/** 同步承接治理任务，只在资产归属模块执行草稿业务删除，逐条事务隔离，失败留到下次每日扫描。 */
@Component
@Slf4j
@RequiredArgsConstructor
@ConditionalOnProperty(name = "skillhub.storage.enabled", havingValue = "true")
public class DraftCleanupListener {
    private final MarketAssetVersionsService versions;
    private final VersionDeleteService deletion;
    private final RedisClient redis;

    /** 固定本轮截止时间和游标，分页及每条删除前检查租约；不能加Async，否则调度器会提前释放锁。 */
    @EventListener
    public void clean(DraftCleanupRequestedEvent request) {
        Objects.requireNonNull(request.cutoff(), "cutoff"); Objects.requireNonNull(request.lockOwner(), "lockOwner");
        if (request.batchSize() < 1 || request.batchSize() > PaginationConstants.MAX_PAGE_SIZE || request.lockOwner().isBlank()) {
            throw new BizException(CommonErrorCode.PARAM_INVALID, "草稿任务参数不合法");
        }
        long started = System.nanoTime(), candidates = 0, deleted = 0, skipped = 0, failed = 0;
        String cursor = null;
        try {
            while (true) {
                renew(request);
                var page = versions.findExpiredDraftIds(cursor, request.cutoff(), request.batchSize());
                if (page.isEmpty()) break;
                for (String id : page) {
                    // 失锁在单条异常捕获之外中止整轮，不允许无锁继续处理剩余批次。
                    renew(request); candidates++;
                    try {
                        if (deletion.deleteExpiredDraft(id, request.cutoff(), () -> renew(request))) deleted++;
                        else skipped++;
                    } catch (BizException ex) {
                        if (ex.getCode() == CommonErrorCode.CONFLICT.getCode() || ex.getCode() == CommonErrorCode.NOT_FOUND.getCode()) skipped++;
                        else failed++;
                        log.warn("草稿清理未删除 versionId={} code={}", id, ex.getCode());
                    } catch (RuntimeException ex) {
                        failed++;
                        log.warn("草稿清理待下轮重试 versionId={} exceptionType={}", id, ex.getClass().getSimpleName());
                    }
                }
                cursor = page.get(page.size() - 1);
                if (page.size() < request.batchSize()) break;
            }
        } finally {
            log.info("草稿清理统计 cutoff={} candidates={} deleted={} skipped={} failed={} durationMs={}",
                    request.cutoff(), candidates, deleted, skipped, failed, (System.nanoTime() - started) / 1_000_000);
        }
    }

    /** 条件续租只更新仍属于本轮的锁；Redis不可用或租约已失效时停止，不重建已丢失的锁。 */
    private void renew(DraftCleanupRequestedEvent request) {
        Instant started = Instant.now();
        boolean renewed = redis.renewIfValue(DraftCleanupRequestedEvent.LOCK_KEY, request.lockOwner(), DraftCleanupRequestedEvent.LEASE);
        if (!renewed || !Instant.now().isBefore(started.plus(DraftCleanupRequestedEvent.LEASE))) {
            throw new BizException(CommonErrorCode.CONFLICT, "草稿清理任务租约已失效");
        }
    }
}
