package com.openjiuwen.marketplace.validation;

import com.openjiuwen.common.error.BizException;
import com.openjiuwen.common.storage.StorageService;
import com.openjiuwen.marketplace.storage.ArtifactStorageService;
import com.openjiuwen.marketplace.storage.StagedArtifact;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.io.ByteArrayInputStream;
import java.security.MessageDigest;
import java.util.HexFormat;

import static org.assertj.core.api.Assertions.*;
import static org.mockito.BDDMockito.*;

/** 暂存适配器以真实管线验证回执、清理范围和成功对象生命周期。 */
@ExtendWith(MockitoExtension.class)
class StagedPackageValidationServiceTest {
    @Mock private StorageService storage;
    @Mock private ArtifactStorageService artifacts;

    /** 只模拟外部存储，ZIP 解析始终执行真实实现。 */
    private StagedPackageValidationService service() {
        return new StagedPackageValidationService(storage, artifacts,
                new ValidationPipeline(new PackageValidationProperties(), new AssetPackageRules((publisher, agents, skills) -> { })));
    }

    @Test @DisplayName("成功校验比对回执并保留MinIO暂存供后续提升")
    void retainsValidStaging() throws Exception {
        byte[] bytes = PackageTestData.sample("skill-sql-reviewer");
        var staged = new StagedArtifact("upload-1", "tmp/upload/upload-1/package.zip", bytes.length,
                HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes)));
        given(storage.open(staged.key(), null)).willReturn(new ByteArrayInputStream(bytes));
        try (var validated = service().validate(staged, PackageValidationContext.empty())) {
            assertThat(validated.result().name()).isEqualTo("skill-sql-reviewer");
            try (var stream = validated.openFile("plugin.yaml")) { assertThat(stream.read()).isNotEqualTo(-1); }
        }
        then(artifacts).shouldHaveNoInteractions();
    }

    @Test @DisplayName("回执指纹不一致时只清理本次uploadId")
    void cleansOwnInvalidStaging() throws Exception {
        byte[] bytes = PackageTestData.sample("skill-sql-reviewer");
        var staged = new StagedArtifact("upload-1", "tmp/upload/upload-1/package.zip", bytes.length, "0".repeat(64));
        given(storage.open(staged.key(), null)).willReturn(new ByteArrayInputStream(bytes));
        assertThatThrownBy(() -> service().validate(staged, PackageValidationContext.empty()))
                .isInstanceOf(PackageValidationException.class).hasMessageContaining("ARTIFACT_INTEGRITY");
        then(artifacts).should().cleanTemp("upload-1");
        then(artifacts).shouldHaveNoMoreInteractions();
    }

    @Test @DisplayName("非法暂存路径在读写对象之前被拒绝")
    void rejectsUntrustedKey() {
        var staged = new StagedArtifact("upload-1", "pkg/existing/1.0.0/package.zip", 1, "0".repeat(64));
        assertThatThrownBy(() -> service().validate(staged, PackageValidationContext.empty())).isInstanceOf(BizException.class);
        then(storage).shouldHaveNoInteractions();
        then(artifacts).shouldHaveNoInteractions();
    }
}
