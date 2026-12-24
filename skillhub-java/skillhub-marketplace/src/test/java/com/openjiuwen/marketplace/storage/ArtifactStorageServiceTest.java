package com.openjiuwen.marketplace.storage;

import com.openjiuwen.common.storage.StorageProperties;
import com.openjiuwen.common.storage.StorageWriteScope;
import com.openjiuwen.common.storage.StorageKeyBuilder;
import com.openjiuwen.common.storage.StorageDeletionQueue;

import com.openjiuwen.common.storage.StorageMetadata;
import com.openjiuwen.common.storage.StorageService;
import com.openjiuwen.common.data.service.MarketAssetVersionsService;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

import java.io.ByteArrayInputStream;
import java.time.Instant;
import java.util.Map;

import static org.assertj.core.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.BDDMockito.*;

/** 校验上传摘要、补偿所有权及数据库事务完成前后的对象操作。 */
@ExtendWith(MockitoExtension.class)
class ArtifactStorageServiceTest {
    @Mock private StorageService storage;
    @Mock private MarketAssetVersionsService versions;
    @Mock private StorageDeletionQueue deletions;

    /** 清理线程绑定的模拟事务状态，避免测试间污染。 */
    @AfterEach
    void clearTransaction() {
        TransactionSynchronizationManager.clear();
    }

    /** 创建被测服务。 */
    private ArtifactStorageService service() {
        return new ArtifactStorageService(storage, new StorageProperties(), versions, deletions);
    }

    @Test
    @DisplayName("暂存摘要对应真实原始字节")
    void stageComputesRealDigest() {
        var staged = service().stage(new ByteArrayInputStream("abc".getBytes(java.nio.charset.StandardCharsets.UTF_8)));
        assertThat(staged.size()).isEqualTo(3);
        assertThat(staged.sha256()).isEqualTo("ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad");
        then(storage).should().uploadFresh(argThat(t -> t.key().equals(staged.key())), any(), eq(3L), eq("application/zip"), argThat(m -> m.get("sha256").equals(staged.sha256())));
    }

    @Test
    @DisplayName("回滚不得删除其他上传请求的正式对象")
    void compensationHonorsOwnership() {
        var scope = StorageWriteScope.allocate(); String mine = scope.uploadId();
        var staged = new StagedArtifact(mine, StorageKeyBuilder.tempPackageKey(mine), 3, "sha", scope);
        String zip = StorageKeyBuilder.packageKey("a", "1.0.0", mine), icon = StorageKeyBuilder.iconForPackage(zip);
        given(storage.metadata(zip))
                .willReturn(new StorageMetadata(3, "application/zip", "etag", Instant.now(), Map.of("upload-id", "other")));
        given(storage.metadata(staged.key()))
                .willReturn(new StorageMetadata(3, "application/zip", "etag", Instant.now(), Map.of("upload-id", mine)));
        given(storage.metadata(icon))
                .willReturn(new StorageMetadata(3, "image/png", "etag", Instant.now(), Map.of("upload-id", "other")));
        service().rollback(staged, "a", "1.0.0");
        then(storage).should(never()).delete(zip);
        then(storage).should(never()).delete(icon);
        then(storage).should().delete(staged.key());
    }

    @Test
    @DisplayName("版本对象登记七天延迟任务，不在事务中删除S3")
    void deletesAfterCommitOnly() {
        TransactionSynchronizationManager.setActualTransactionActive(true);
        TransactionSynchronizationManager.initSynchronization();
        Instant deadline = Instant.now().plus(StorageDeletionQueue.RETENTION);
        given(deletions.enqueue(eq("pkg/a/1.0.0/package.zip"), any())).willReturn(deadline);
        assertThat(service().deleteVersionAfterCommit("a", "1.0.0", "pkg/a/1.0.0/package.zip")).isEqualTo(deadline);
        then(storage).shouldHaveNoInteractions();
        then(deletions).should().enqueue(eq("pkg/a/1.0.0/package.zip"), any());
    }

    @Test
    @DisplayName("版本删除的数据库事务回滚时不删除对象")
    void rollbackKeepsVersionObjects() {
        TransactionSynchronizationManager.setActualTransactionActive(true);
        TransactionSynchronizationManager.initSynchronization();
        service().deleteVersionAfterCommit("a", "1.0.0", "pkg/a/1.0.0/package.zip");
        then(storage).shouldHaveNoInteractions();
    }

    @Test
    @DisplayName("登记阶段不访问对象，引用保护交由延迟任务执行前检查")
    void delayedDeleteProtectsNewReference() {
        TransactionSynchronizationManager.setActualTransactionActive(true);
        TransactionSynchronizationManager.initSynchronization();
        service().deleteVersionAfterCommit("a", "1.0.0", "pkg/a/1.0.0/package.zip");
        then(storage).shouldHaveNoInteractions();
        then(versions).shouldHaveNoInteractions();
    }

    @Test @DisplayName("删除新版本只清理数据库记录的上传目录及同目录图标")
    void deletionUsesExactIsolatedDirectory() {
        String key = StorageWriteScope.allocate().packageFile("a", "1.0.0").key();
        TransactionSynchronizationManager.setActualTransactionActive(true); TransactionSynchronizationManager.initSynchronization();
        service().deleteVersionAfterCommit("a", "1.0.0", key);
        then(deletions).should().enqueue(eq(key), any());
        then(storage).shouldHaveNoInteractions();
    }

    @Test
    @DisplayName("事务内禁止转正，防止 S3 操作持有数据库事务")
    void promotionRejectsDatabaseTransaction() {
        TransactionSynchronizationManager.setActualTransactionActive(true);
        assertThatThrownBy(() -> service().promote(new StagedArtifact("u", "tmp/upload/u/package.zip", 3, "sha"), "a", "1.0.0"))
                .isInstanceOf(IllegalStateException.class);
        then(storage).shouldHaveNoInteractions();
    }
}
