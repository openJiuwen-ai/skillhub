package com.openjiuwen.governance.job;

import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import com.openjiuwen.common.error.BizException;
import com.openjiuwen.common.error.CommonErrorCode;
import com.openjiuwen.common.storage.StorageKeyBuilder;
import com.openjiuwen.common.storage.StorageService;
import com.openjiuwen.common.storage.StorageDeletionQueue;
import com.openjiuwen.common.data.entity.MarketAssetVersions;
import com.openjiuwen.common.data.service.MarketAssetVersionsService;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.scheduling.annotation.EnableScheduling;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import java.time.Duration;
import java.time.Instant;

/** 对象补偿兜底任务。每日回表对账，只清理超过宽限期的暂存包及无版本引用的资产对象。 */
@Component
@EnableScheduling
@Slf4j
@RequiredArgsConstructor
@ConditionalOnProperty(name = {"skillhub.storage.enabled", "skillhub.storage.cleanup.enabled"}, havingValue = "true")
public class StorageCleanupJob {
    private final StorageService storage;
    private final MarketAssetVersionsService versions;
    private final StorageDeletionQueue deletions;

    /** 分页对账支持进程重启后恢复，无需新增补偿表；扫描失败等待下次任务。 */
    @Scheduled(cron = "${skillhub.storage.cleanup.cron:0 0 3 * * *}", zone = "Asia/Shanghai")
    public void clean() {
        scan("tmp/upload/", Duration.ofDays(1));
        scan("pkg/", Duration.ofDays(7));
    }

    /** 宽限期避免与正在上传的对象冲突，正式对象还需检查数据库引用和暂存回执。 */
    private void scan(String prefix, Duration grace) {
        String cursor = null;
        do {
            var page = storage.list(prefix, cursor);
            for (String key : page.keys()) {
                try {
                    cleanOne(key, grace);
                } catch (BizException ex) {
                    if (ex.getCode() != CommonErrorCode.NOT_FOUND.getCode()) {
                        log.warn("对象对账待重试 key={} code={}", key, ex.getCode());
                    }
                }
            }
            cursor = page.nextCursor();
        } while (cursor != null);
    }

    /** 仅处理标准暂存包、正式包及图标，其他业务对象由各自保留策略管理。 */
    private void cleanOne(String key, Duration grace) {
        boolean temporary = key.matches("tmp/upload/[A-Za-z0-9-]+/package\\.zip");
        boolean artifact = StorageKeyBuilder.isArtifactKey(key);
        if (!temporary && !artifact) {
            return;
        }
        var metadata = storage.metadata(key);
        if (metadata.modifiedAt() == null || metadata.modifiedAt().isAfter(Instant.now().minus(grace))) {
            return;
        }
        if (artifact) {
            String packageKey = StorageKeyBuilder.packageForArtifact(key);
            if (versions.count(Wrappers.<MarketAssetVersions>lambdaQuery().eq(MarketAssetVersions::getFilePath, packageKey)) > 0) {
                return;
            }
            String uploadId = metadata.attributes().get("upload-id");
            if (uploadId != null && storage.exists(StorageKeyBuilder.tempPackageKey(uploadId))) {
                return;
            }
            // 发现无引用对象不立即物理删除，重新开启七天保护，队列丢失时仍可安全恢复重试。
            deletions.observeOrphan(packageKey, Instant.now());
            return;
        }
        storage.delete(key);
        log.info("已清理过期无引用对象 key={}", key);
    }
}
