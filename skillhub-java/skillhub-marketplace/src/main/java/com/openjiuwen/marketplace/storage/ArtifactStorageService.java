package com.openjiuwen.marketplace.storage;

import com.openjiuwen.common.storage.StorageProperties;

import com.openjiuwen.common.error.BizException;
import com.openjiuwen.common.error.CommonErrorCode;
import com.openjiuwen.common.storage.StorageKeyBuilder;
import com.openjiuwen.common.storage.StorageService;
import com.openjiuwen.common.storage.StorageWriteScope;
import com.openjiuwen.common.storage.StorageDeletionQueue;
import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import com.openjiuwen.common.data.entity.MarketAssetVersions;
import com.openjiuwen.common.data.service.MarketAssetVersionsService;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.Map;
import java.util.Objects;
import java.time.Instant;

/** 资产包存储编排。处理独立路径暂存/转正与补偿，逻辑版本唯一性由发布事务和数据库约束保证。 */
@Service
@Slf4j
@RequiredArgsConstructor
@ConditionalOnProperty(name = "skillhub.storage.enabled", havingValue = "true")
public class ArtifactStorageService {
    private final StorageService storage;
    private final StorageProperties properties;
    private final MarketAssetVersionsService versions;
    private final StorageDeletionQueue deletions;

    /**
     * 限量落本地临时文件并计算摘要后上传，避免将整个包载入堆内存。
     * @param input ZIP 输入流，调用方负责关闭
     * @return 随机上传 ID、精确大小及真实整包摘要
     */
    public StagedArtifact stage(InputStream input) {
        Objects.requireNonNull(input, "上传流不能为空");
        Path local = null;
        try {
            local = Files.createTempFile("skillhub-upload-", ".zip");
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            long size = 0;
            try (var output = Files.newOutputStream(local)) {
                byte[] buffer = new byte[8192];
                int count;
                while ((count = input.read(buffer)) != -1) {
                    size += count;
                    if (size > properties.getMaxUploadBytes()) {
                        throw new BizException(CommonErrorCode.PARAM_INVALID, "资产包超过上传大小限制");
                    }
                    digest.update(buffer, 0, count);
                    output.write(buffer, 0, count);
                }
            }
            if (size == 0) {
                throw new BizException(CommonErrorCode.PARAM_INVALID, "资产包不能为空");
            }
            var scope = StorageWriteScope.allocate();
            String uploadId = scope.uploadId();
            String sha256 = HexFormat.of().formatHex(digest.digest());
            String key = StorageKeyBuilder.tempPackageKey(uploadId);
            try (InputStream file = Files.newInputStream(local)) {
                storage.uploadFresh(scope.temporaryPackage(), file, size, "application/zip", Map.of("sha256", sha256,
                        "size", Long.toString(size), "upload-id", uploadId));
            }
            return new StagedArtifact(uploadId, key, size, sha256, scope);
        } catch (IOException | NoSuchAlgorithmException ex) {
            throw new BizException(CommonErrorCode.SERVICE_UNAVAILABLE, "资产包暂存失败");
        } finally {
            if (local != null) {
                try {
                    Files.deleteIfExists(local);
                } catch (IOException ex) {
                    log.warn("上传本地临时文件清理失败 exceptionType={}", ex.getClass().getSimpleName());
                }
            }
        }
    }

    /**
     * 已通过包校验的暂存对象转正。必须在数据库事务外调用，返回的 Key 交由发布服务落库。
     * 转正不删除临时对象，发布事务完成后调用 bindPublication 完成清理或补偿。
     */
    public String promote(StagedArtifact staged, String assetId, String version) {
        requireOutsideTransaction();
        Objects.requireNonNull(staged, "暂存回执不能为空");
        String source = StorageKeyBuilder.tempPackageKey(staged.uploadId());
        if (!source.equals(staged.key())) {
            throw new BizException(CommonErrorCode.PARAM_INVALID);
        }
        var metadata = storage.metadata(source);
        if (metadata.size() != staged.size() || !Objects.equals(metadata.attributes().get("sha256"), staged.sha256())
                || !Objects.equals(metadata.attributes().get("upload-id"), staged.uploadId())) {
            throw new BizException(CommonErrorCode.BUSINESS_ERROR, "暂存对象与上传回执不一致");
        }
        var target = scope(staged).packageFile(assetId, version);
        storage.copyFresh(source, target, Map.of("sha256", staged.sha256(), "size", Long.toString(staged.size()),
                "asset-id", assetId, "version", version, "upload-id", staged.uploadId()));
        return target.key();
    }

    /** 校验管线提取的 PNG 图标单独保存，复用同一上传回执以便失败时按所有权补偿。 */
    public void uploadIcon(StagedArtifact staged, String assetId, String version, InputStream input,
                           long size, String sha256) {
        requireOutsideTransaction();
        Objects.requireNonNull(staged, "暂存回执不能为空");
        if (sha256 == null || !sha256.matches("[a-fA-F0-9]{64}")) {
            throw new BizException(CommonErrorCode.PARAM_INVALID, "图标摘要不合法");
        }
        storage.uploadFresh(scope(staged).iconFile(assetId, version), input, size, "image/png",
                Map.of("upload-id", staged.uploadId(), "asset-id", assetId, "version", version,
                        "sha256", sha256, "size", Long.toString(size)));
    }

    /**
     * 草稿送审前只读核对原对象路径、大小及上传时记录的整包摘要；不分配写权限或补偿删除原对象。
     * 网络读取必须在数据库事务外执行，锁内由调用方再次核对版本记录未被更换。
     */
    public void verifyStoredPackage(String assetId, String version, String key, Long size, String sha256) {
        requireOutsideTransaction();
        if (!StorageKeyBuilder.matchesPackage(assetId, version, key) || size == null || size <= 0
                || sha256 == null || !sha256.matches("[a-fA-F0-9]{64}")) {
            throw new BizException(CommonErrorCode.BUSINESS_ERROR, "草稿包路径、大小或摘要不完整");
        }
        var metadata = storage.metadata(key);
        if (metadata.size() != size || !sha256.equalsIgnoreCase(metadata.attributes().get("sha256"))) {
            throw new BizException(CommonErrorCode.BUSINESS_ERROR, "草稿包与已保存的大小或摘要不一致");
        }
    }

    /**
     * 在发布数据库事务开始后立即登记回调。提交后清理暂存，回滚后仅删除本次请求新增对象。
     * 无活动事务时拒绝，避免补偿被静默跳过。
     */
    public void bindPublication(StagedArtifact staged, String assetId, String version) {
        if (!TransactionSynchronizationManager.isActualTransactionActive()
                || !TransactionSynchronizationManager.isSynchronizationActive()) {
            throw new IllegalStateException("发布补偿必须绑定到活动的数据库事务");
        }
        String target = StorageKeyBuilder.packageKey(assetId, version, staged.uploadId());
        TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
            /** 事务完成后执行对象操作，失败留给对象对账任务重试。 */
            @Override
            public void afterCompletion(int status) {
                if (status == STATUS_ROLLED_BACK) {
                    cleanOwned(target, staged.uploadId());
                    cleanOwned(StorageKeyBuilder.iconKey(assetId, version, staged.uploadId()), staged.uploadId());
                }
                // UNKNOWN 状态保留正式对象，避免误删可能已经提交的版本。
                if (status != STATUS_UNKNOWN) {
                    cleanTemp(staged.uploadId());
                }
            }
        });
    }

    /** 发布事务无法开启等失败场景，调用方在事务外显式补偿。 */
    public void rollback(StagedArtifact staged, String assetId, String version) {
        requireOutsideTransaction();
        cleanOwned(StorageKeyBuilder.packageKey(assetId, version, staged.uploadId()), staged.uploadId());
        cleanOwned(StorageKeyBuilder.iconKey(assetId, version, staged.uploadId()), staged.uploadId());
        cleanTemp(staged.uploadId());
    }

    /** 幂等清理暂存文件，失败只记录对象 Key，由 GC 对账兜底。 */
    public void cleanTemp(String uploadId) {
        cleanOwned(StorageKeyBuilder.tempPackageKey(uploadId), uploadId);
    }

    /** 在删除事务中预登记七天延迟清理，执行器在事务提交后回表判断；Redis失败阻止提交，不执行事务内S3操作。 */
    public Instant deleteVersionAfterCommit(String assetId, String version, String packageKey) {
        if (!TransactionSynchronizationManager.isActualTransactionActive()
                || !TransactionSynchronizationManager.isSynchronizationActive()) {
            throw new IllegalStateException("版本对象删除必须绑定到数据库事务");
        }
        if (!StorageKeyBuilder.matchesPackage(assetId, version, packageKey)) throw new BizException(CommonErrorCode.PARAM_INVALID, "版本对象路径不匹配");
        return deletions.enqueue(packageKey, Instant.now());
    }

    /** 仅清理 upload-id 一致的对象，禁止对同版本其他请求的对象执行补偿删除。 */
    private void cleanOwned(String key, String uploadId) {
        try {
            if (key.startsWith("pkg/") && referenced(key)) {
                return;
            }
            if (Objects.equals(storage.metadata(key).attributes().get("upload-id"), uploadId)) {
                storage.delete(key);
            }
        } catch (BizException ex) {
            if (ex.getCode() != CommonErrorCode.NOT_FOUND.getCode()) {
                log.warn("对象补偿待重试 key={} code={}", key, ex.getCode());
            }
        }
    }

    /** ZIP 和图标都以所在版本 ZIP 的数据库引用作为保留依据。 */
    private boolean referenced(String key) {
        String zip = StorageKeyBuilder.packageForArtifact(key);
        return versions.count(Wrappers.<MarketAssetVersions>lambdaQuery().eq(MarketAssetVersions::getFilePath, zip)) > 0;
    }

    /** 跨存储没有分布式事务，对象写入必须先于数据库事务。 */
    private void requireOutsideTransaction() {
        if (TransactionSynchronizationManager.isActualTransactionActive()) {
            throw new IllegalStateException("对象转正和补偿必须在数据库事务外调用");
        }
    }

    /** 写权限只来自本进程新分配的范围，不能从数据库路径或只读暂存回执重建。 */
    private StorageWriteScope scope(StagedArtifact staged) {
        if (staged.writeScope() == null || !staged.uploadId().equals(staged.writeScope().uploadId())) {
            throw new BizException(CommonErrorCode.PARAM_INVALID, "暂存回执不包含本次上传写入范围");
        }
        return staged.writeScope();
    }
}
