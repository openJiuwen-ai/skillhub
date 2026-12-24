package com.openjiuwen.marketplace.validation;

import com.openjiuwen.common.error.BizException;
import com.openjiuwen.common.error.CommonErrorCode;
import com.openjiuwen.common.storage.StorageKeyBuilder;
import com.openjiuwen.common.storage.StorageService;
import com.openjiuwen.marketplace.storage.ArtifactStorageService;
import com.openjiuwen.marketplace.storage.StagedArtifact;
import lombok.RequiredArgsConstructor;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Service;

import java.io.IOException;
import java.util.Objects;

/** MinIO 暂存与公共管线的适配器，供后续上传/草稿/Git 发布编排调用。 */
@Service
@RequiredArgsConstructor
@ConditionalOnProperty(name = "skillhub.storage.enabled", havingValue = "true")
public class StagedPackageValidationService {
    private final StorageService storage;
    private final ArtifactStorageService artifacts;
    private final ValidationPipeline pipeline;

    /** 校验服务生成的暂存回执，失败只清理归属本次上传的临时对象，成功资源由调用方关闭。 */
    public ValidatedPackage validate(StagedArtifact staged, PackageValidationContext context) {
        Objects.requireNonNull(staged, "staged");
        Objects.requireNonNull(context, "context");
        if (!StorageKeyBuilder.tempPackageKey(staged.uploadId()).equals(staged.key())) {
            throw new BizException(CommonErrorCode.PARAM_INVALID, "暂存回执路径不匹配");
        }
        ValidatedPackage validated = null;
        try (var input = storage.open(staged.key(), null)) {
            validated = pipeline.validate(input, "package.zip", context.withArtifact(staged.size(), staged.sha256()));
        } catch (PackageValidationException ex) {
            artifacts.cleanTemp(staged.uploadId());
            throw ex;
        } catch (IOException ex) {
            if (validated != null) validated.close();
            throw new BizException(CommonErrorCode.SERVICE_UNAVAILABLE, "暂存包读取失败");
        }
        return validated;
    }
}
