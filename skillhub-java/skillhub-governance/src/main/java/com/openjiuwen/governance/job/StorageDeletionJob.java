package com.openjiuwen.governance.job;

import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import com.openjiuwen.common.data.entity.MarketAssetVersions;
import com.openjiuwen.common.data.service.MarketAssetVersionsService;
import com.openjiuwen.common.storage.*;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.scheduling.annotation.*;
import org.springframework.stereotype.Component;
import java.time.*;
import java.util.UUID;

/** 七天保护期后的对象清理及重试。数据库引用为准，回滚或重新引用的对象不会被删除。 */
@Component
@EnableScheduling
@Slf4j
@RequiredArgsConstructor
@ConditionalOnProperty(name = "skillhub.storage.enabled", havingValue = "true")
public class StorageDeletionJob {
    private final StorageDeletionQueue queue;
    private final StorageService storage;
    private final MarketAssetVersionsService versions;

    /** 分钟级扫描，单批50项；Redis或存储故障保留原任务等待下一轮，不使用内存队列伪装持久化。 */
    @Scheduled(fixedDelay = 60000)
    public void clean() { cleanAt(Instant.now()); }

    /** 带显式时间的执行边界，测试可验证七天前后行为而无需修改正式保留期。 */
    void cleanAt(Instant now) {
        try { for (String member : queue.due(now)) cleanOne(member, now); }
        catch (RuntimeException ex) { log.warn("对象删除队列暂不可用 exceptionType={}", ex.getClass().getSimpleName()); }
    }

    /** 按对象路径互斥；每次删除前回表和重读保护期，删除缺失对象按存储幂等语义处理。 */
    private void cleanOne(String member, Instant now) {
        StorageDeletionQueue.Ticket ticket;
        try { ticket = queue.decode(member); }
        catch (RuntimeException ex) {
            queue.acknowledge(member);
            log.warn("已移除非法对象删除任务 exceptionType={}", ex.getClass().getSimpleName());
            return;
        }
        String owner = UUID.randomUUID().toString();
        if (!queue.acquire(ticket, owner)) return;
        try {
            long retained = queue.retainedUntil(ticket);
            if (retained > now.toEpochMilli()) { queue.retry(member, Instant.ofEpochMilli(retained)); return; }
            if (versions.count(Wrappers.<MarketAssetVersions>lambdaQuery().eq(MarketAssetVersions::getFilePath, ticket.packageKey())) == 0) {
                storage.delete(ticket.packageKey());
                storage.delete(StorageKeyBuilder.iconForPackage(ticket.packageKey()));
            }
            queue.acknowledge(member);
        } catch (RuntimeException ex) {
            queue.retry(member, now.plusSeconds(60));
            log.warn("版本对象删除待重试 exceptionType={}", ex.getClass().getSimpleName());
        } finally { queue.release(ticket, owner); }
    }
}
