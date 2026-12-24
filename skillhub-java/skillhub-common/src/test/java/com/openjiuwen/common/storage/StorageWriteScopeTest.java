package com.openjiuwen.common.storage;

import com.openjiuwen.common.error.BizException;
import org.junit.jupiter.api.Test;
import software.amazon.awssdk.core.sync.RequestBody;
import software.amazon.awssdk.services.s3.S3Client;
import software.amazon.awssdk.services.s3.model.*;
import software.amazon.awssdk.services.s3.presigner.S3Presigner;
import org.mockito.ArgumentCaptor;
import java.io.ByteArrayInputStream;
import java.util.Map;
import static org.assertj.core.api.Assertions.*;
import static org.mockito.BDDMockito.*;

/** 验证新上传的一次目标许可，以及旧路径与独立路径的归属边界。 */
class StorageWriteScopeTest {
    /** 索引数据和清单均来自不可恢复的随机构建范围，路径只读且分配、消费都只能一次。 */
    @Test void indexSnapshotTargetsAreRandomAndSingleUse() {
        var scope = StorageWriteScope.allocate();
        assertThat(scope.indexBuildId()).matches("[a-f0-9]{32}");
        var records = scope.indexRecords("skill"); var manifest = scope.indexManifest("skill"); var catalog = scope.indexManifest("catalog");
        assertThat(records.key()).isEqualTo("index/skill/" + scope.indexBuildId() + "/records.ndjson");
        assertThat(manifest.key()).isEqualTo(StorageKeyBuilder.indexManifestKey("skill", scope.indexBuildId()));
        assertThat(catalog.key()).isEqualTo(StorageKeyBuilder.indexManifestKey("catalog", scope.indexBuildId()));
        assertThatThrownBy(() -> scope.indexRecords("skill")).isInstanceOf(BizException.class);
        assertThatThrownBy(() -> scope.indexManifest("catalog")).isInstanceOf(BizException.class);
        records.claim(); assertThatThrownBy(records::claim).isInstanceOf(BizException.class);
        assertThat(StorageWriteScope.allocate().indexBuildId()).isNotEqualTo(scope.indexBuildId());
        assertThatThrownBy(() -> scope.indexManifest("../catalog")).isInstanceOf(BizException.class);
    }

    /** 索引的三类新目标复用同一兼容PUT，不发送旧MinIO不兼容的条件头，也不能重放许可。 */
    @Test void indexSnapshotFreshPutsConsumePermitsWithoutConditionalHeaders() {
        var client = mock(S3Client.class);
        var storage = new S3StorageServiceImpl(client, mock(S3Presigner.class), new StorageProperties());
        var scope = StorageWriteScope.allocate();
        for (var target : new StorageWriteScope.Target[]{scope.indexRecords("skill"), scope.indexManifest("skill"), scope.indexManifest("catalog")}) {
            storage.uploadFresh(target, new ByteArrayInputStream(new byte[]{1}), 1, "application/json", Map.of());
            assertThatThrownBy(() -> storage.uploadFresh(target, new ByteArrayInputStream(new byte[]{9}), 1, "application/json", Map.of()))
                    .isInstanceOf(BizException.class);
        }
        var requests = ArgumentCaptor.forClass(PutObjectRequest.class);
        then(client).should(times(3)).putObject(requests.capture(), any(RequestBody.class));
        assertThat(requests.getAllValues()).allSatisfy(request ->
                assertThat(request.overrideConfiguration().map(c -> c.headers().get("If-None-Match")).orElse(null)).isNull());
        then(client).shouldHaveNoMoreInteractions();
    }

    @Test void issuedTargetsCannotBeRecreatedOrBoundToAnotherVersion() {
        var scope = StorageWriteScope.allocate(); var target = scope.packageFile("asset", "1.0.0");
        assertThat(target.key()).isEqualTo(StorageKeyBuilder.packageKey("asset", "1.0.0", scope.uploadId()));
        assertThat(scope.iconFile("asset", "1.0.0").key()).isEqualTo(StorageKeyBuilder.iconForPackage(target.key()));
        assertThatThrownBy(() -> scope.packageFile("asset", "1.0.0")).isInstanceOf(BizException.class);
        assertThatThrownBy(() -> scope.iconFile("other", "1.0.0")).isInstanceOf(BizException.class);
        assertThatThrownBy(() -> scope.packageFile("asset", "2.0.0")).isInstanceOf(BizException.class);
        assertThat(StorageWriteScope.allocate().packageFile("asset", "1.0.0").key()).isNotEqualTo(target.key());
    }
    @Test void pathValidationPreservesLegacyAndRejectsCrossAssetOrArbitraryDirectory() {
        String key = StorageWriteScope.allocate().packageFile("asset", "1.0.0").key();
        assertThat(StorageKeyBuilder.matchesPackage("asset", "1.0.0", key)).isTrue();
        assertThat(StorageKeyBuilder.matchesPackage("asset", "1.0.0", "pkg/asset/1.0.0/package.zip")).isTrue();
        assertThat(StorageKeyBuilder.isArtifactKey(StorageKeyBuilder.iconForPackage(key))).isTrue();
        assertThat(StorageKeyBuilder.packageForArtifact(StorageKeyBuilder.iconForPackage(key))).isEqualTo(key);
        for (String invalid : new String[]{key.replace("/asset/", "/other/"), key.replace("/1.0.0/", "/2.0.0/"), "pkg/asset/1.0.0/arbitrary/package.zip",
                key.replace("/package.zip", "/extra/package.zip"), "pkg/asset/1.0.0/../package.zip", "/pkg/asset/1.0.0/package.zip"}) {
            assertThat(StorageKeyBuilder.matchesPackage("asset", "1.0.0", invalid)).as(invalid).isFalse();
        }
    }
    @Test void freshPutOmitsConditionalHeaderAndConsumesTargetBeforeRequest() {
        var client = mock(S3Client.class); var properties = new StorageProperties(); properties.setBucket("skillhub");
        var storage = new S3StorageServiceImpl(client, mock(S3Presigner.class), properties);
        var target = StorageWriteScope.allocate().packageFile("asset", "1.0.0");
        storage.uploadFresh(target, new ByteArrayInputStream(new byte[]{1}), 1, "application/zip", Map.of());
        assertThatThrownBy(() -> storage.uploadFresh(target, new ByteArrayInputStream(new byte[]{9}), 1, "application/zip", Map.of())).isInstanceOfSatisfying(BizException.class, e -> assertThat(e.getCode()).isEqualTo(10010));
        var request = ArgumentCaptor.forClass(PutObjectRequest.class); then(client).should(times(1)).putObject(request.capture(), any(RequestBody.class));
        assertThat(request.getValue().key()).isEqualTo(target.key());
        assertThat(request.getValue().overrideConfiguration().map(c -> c.headers().get("If-None-Match")).orElse(null)).isNull(); then(client).shouldHaveNoMoreInteractions();
    }
    @Test void failedRemoteAttemptCannotReuseItsTarget() {
        var client = mock(S3Client.class); var properties = new StorageProperties(); properties.setBucket("skillhub");
        given(client.putObject(any(PutObjectRequest.class), any(RequestBody.class))).willThrow(S3Exception.builder().statusCode(503).build());
        var storage = new S3StorageServiceImpl(client, mock(S3Presigner.class), properties); var target = StorageWriteScope.allocate().temporaryPackage();
        assertThatThrownBy(() -> storage.uploadFresh(target, new ByteArrayInputStream(new byte[]{1}), 1, "application/zip", Map.of())).isInstanceOf(BizException.class);
        assertThatThrownBy(() -> storage.uploadFresh(target, new ByteArrayInputStream(new byte[]{9}), 1, "application/zip", Map.of())).isInstanceOfSatisfying(BizException.class, e -> assertThat(e.getCode()).isEqualTo(10010));
        then(client).should(times(1)).putObject(any(PutObjectRequest.class), any(RequestBody.class)); then(client).shouldHaveNoMoreInteractions();
    }
}
