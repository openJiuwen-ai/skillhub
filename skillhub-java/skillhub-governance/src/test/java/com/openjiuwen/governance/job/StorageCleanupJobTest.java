package com.openjiuwen.governance.job;

import com.openjiuwen.common.storage.StorageMetadata;
import com.openjiuwen.common.storage.StoragePage;
import com.openjiuwen.common.storage.StorageService;
import com.openjiuwen.common.storage.StorageWriteScope;
import com.openjiuwen.common.storage.StorageKeyBuilder;
import com.openjiuwen.common.storage.StorageDeletionQueue;
import com.openjiuwen.common.data.service.MarketAssetVersionsService;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.BDDMockito.*;

/** 对账清理保护有引用对象和正在发布对象。 */
@ExtendWith(MockitoExtension.class)
class StorageCleanupJobTest {
    @Mock private StorageService storage;
    @Mock private MarketAssetVersionsService versions;
    @Mock private StorageDeletionQueue deletions;
    @InjectMocks private StorageCleanupJob job;

    @Test
    @DisplayName("过期暂存删除，孤儿延迟排队，已引用版本和近期对象保留")
    void cleanupProtectsReferencedObjects() {
        String oldTemp = "tmp/upload/old/package.zip";
        String orphan = "pkg/orphan/1.0.0/package.zip";
        String live = "pkg/live/1.0.0/package.zip";
        String recent = "pkg/new/1.0.0/package.zip";
        given(storage.list("tmp/upload/", null)).willReturn(new StoragePage(List.of(oldTemp), null));
        given(storage.list("pkg/", null)).willReturn(new StoragePage(List.of(orphan, live, recent), null));
        var old = new StorageMetadata(1, "application/zip", "e", Instant.now().minus(Duration.ofDays(8)), Map.of());
        given(storage.metadata(oldTemp)).willReturn(old);
        given(storage.metadata(orphan)).willReturn(old);
        given(storage.metadata(live)).willReturn(old);
        given(storage.metadata(recent)).willReturn(new StorageMetadata(1, "application/zip", "e", Instant.now(), Map.of()));
        given(versions.count(any())).willReturn(0L, 1L);
        job.clean();
        then(storage).should().delete(oldTemp);
        then(storage).should(never()).delete(orphan);
        then(deletions).should().observeOrphan(eq(orphan), any());
        then(storage).should(never()).delete(live);
        then(storage).should(never()).delete(recent);
    }

    @Test @DisplayName("隔离路径按同目录ZIP回表，保留胜出版本并为无引用输家排队")
    void isolatedDirectoriesHaveIndependentReferenceProtection() {
        // 该测试会解析真实Wrapper参数，显式初始化共享实体映射，避免依赖其他测试的全局缓存。
        com.baomidou.mybatisplus.core.metadata.TableInfoHelper.initTableInfo(
                new org.apache.ibatis.builder.MapperBuilderAssistant(new com.baomidou.mybatisplus.core.MybatisConfiguration(), "cleanup-test"),
                com.openjiuwen.common.data.entity.MarketAssetVersions.class);
        String winner = StorageWriteScope.allocate().packageFile("a", "1.0.0").key();
        String loser = StorageWriteScope.allocate().packageFile("a", "1.0.0").key(); String loserIcon = StorageKeyBuilder.iconForPackage(loser);
        String active = StorageWriteScope.allocate().packageFile("a", "2.0.0").key(); String activeUpload = active.split("/")[3];
        given(storage.list("tmp/upload/", null)).willReturn(new StoragePage(List.of(), null));
        given(storage.list("pkg/", null)).willReturn(new StoragePage(List.of(winner, loser, loserIcon, active), null));
        var old = new StorageMetadata(1, "application/zip", "e", Instant.now().minus(Duration.ofDays(8)), Map.of());
        given(storage.metadata(winner)).willReturn(old); given(storage.metadata(loser)).willReturn(old); given(storage.metadata(loserIcon)).willReturn(old);
        given(storage.metadata(active)).willReturn(new StorageMetadata(1, "application/zip", "e", old.modifiedAt(), Map.of("upload-id", activeUpload)));
        given(storage.exists(StorageKeyBuilder.tempPackageKey(activeUpload))).willReturn(true);
        given(versions.count(any())).willAnswer(call -> {
            var wrapper = (com.baomidou.mybatisplus.core.conditions.AbstractWrapper<?, ?, ?>) call.getArgument(0);
            wrapper.getSqlSegment(); return wrapper.getParamNameValuePairs().containsValue(winner) ? 1L : 0L;
        });
        job.clean();
        then(storage).should(never()).delete(loser); then(storage).should(never()).delete(loserIcon);
        then(deletions).should(times(2)).observeOrphan(eq(loser), any());
        then(storage).should(never()).delete(winner); then(storage).should(never()).delete(active);
    }
}
