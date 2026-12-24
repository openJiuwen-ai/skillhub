package com.openjiuwen.common.storage;

import com.openjiuwen.common.error.BizException;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import software.amazon.awssdk.auth.credentials.AwsBasicCredentials;
import software.amazon.awssdk.auth.credentials.StaticCredentialsProvider;
import software.amazon.awssdk.core.sync.RequestBody;
import software.amazon.awssdk.regions.Region;
import software.amazon.awssdk.services.s3.S3Client;
import software.amazon.awssdk.services.s3.model.*;
import software.amazon.awssdk.services.s3.presigner.S3Presigner;

import java.io.ByteArrayInputStream;
import java.util.Map;

import static org.assertj.core.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.BDDMockito.*;

/** 存储错误分类及条件写入验证，不连接真实对象存储。 */
@ExtendWith(MockitoExtension.class)
class S3StorageServiceTest {
    @Mock private S3Client client;
    @Mock private S3Presigner presigner;

    /** 提供测试存储配置。 */
    private StorageProperties properties() {
        var properties = new StorageProperties();
        properties.setBucket("skillhub");
        return properties;
    }

    @Test
    @DisplayName("条件上传必须携带 If-None-Match，禁止同版本覆盖")
    void uploadUsesAtomicCondition() {
        var storage = new S3StorageServiceImpl(client, presigner, properties());
        storage.upload("pkg/a/1.0.0/package.zip", new ByteArrayInputStream(new byte[]{1}), 1, "application/zip", Map.of());
        var request = ArgumentCaptor.forClass(PutObjectRequest.class);
        then(client).should().putObject(request.capture(), any(RequestBody.class));
        assertThat(request.getValue().overrideConfiguration().orElseThrow().headers())
                .containsEntry("If-None-Match", java.util.List.of("*"));
    }

    @Test
    @DisplayName("条件冲突返回版本已存在")
    void conflictHasBusinessCode() {
        given(client.putObject(any(PutObjectRequest.class), any(RequestBody.class)))
                .willThrow(S3Exception.builder().statusCode(412).build());
        var storage = new S3StorageServiceImpl(client, presigner, properties());
        assertThatThrownBy(() -> storage.upload("pkg/a/1.0.0/package.zip", new ByteArrayInputStream(new byte[]{1}),
                1, "application/zip", Map.of())).isInstanceOfSatisfying(BizException.class, ex -> assertThat(ex.getCode()).isEqualTo(10010));
    }

    @Test
    @DisplayName("条件上传404为依赖不兼容且只发一次PUT，不得回退覆盖")
    void conditionalWrite404FailsClosedWithoutUnconditionalRetry() {
        given(client.putObject(any(PutObjectRequest.class), any(RequestBody.class)))
                .willThrow(S3Exception.builder().statusCode(404).build());
        var storage = new S3StorageServiceImpl(client, presigner, properties());
        assertThatThrownBy(() -> storage.upload("pkg/a/1.0.0/package.zip", new ByteArrayInputStream(new byte[]{1}),
                1, "application/zip", Map.of())).isInstanceOfSatisfying(BizException.class, ex -> {
                    assertThat(ex.getCode()).isEqualTo(10009);
                    assertThat(ex.getMessage()).contains("防覆盖写入失败");
                });
        var request = ArgumentCaptor.forClass(PutObjectRequest.class);
        then(client).should(times(1)).putObject(request.capture(), any(RequestBody.class));
        assertThat(request.getValue().overrideConfiguration().orElseThrow().headers())
                .containsEntry("If-None-Match", java.util.List.of("*"));
        then(client).shouldHaveNoMoreInteractions();
    }

    @Test
    @DisplayName("旧MinIO条件冲突304仍返回版本已存在，不得重试覆盖")
    void legacyConditionalConflict304IsNotSuccess() {
        given(client.putObject(any(PutObjectRequest.class), any(RequestBody.class)))
                .willThrow(S3Exception.builder().statusCode(304).build());
        var storage = new S3StorageServiceImpl(client, presigner, properties());
        assertThatThrownBy(() -> storage.upload("pkg/a/1.0.0/package.zip", new ByteArrayInputStream(new byte[]{1}),
                1, "application/zip", Map.of())).isInstanceOfSatisfying(BizException.class, ex -> assertThat(ex.getCode()).isEqualTo(10010));
        then(client).should(times(1)).putObject(any(PutObjectRequest.class), any(RequestBody.class));
        then(client).shouldHaveNoMoreInteractions();
    }

    @Test
    @DisplayName("服务故障不可伪装为对象不存在")
    void existsDistinguishesOutage() {
        var storage = new S3StorageServiceImpl(client, presigner, properties());
        given(client.headObject(any(HeadObjectRequest.class))).willThrow(S3Exception.builder().statusCode(404).build());
        assertThat(storage.exists("pkg/a/1.0.0/package.zip")).isFalse();
        given(client.headObject(any(HeadObjectRequest.class))).willThrow(S3Exception.builder().statusCode(503).build());
        assertThatThrownBy(() -> storage.exists("pkg/a/1.0.0/package.zip"))
                .isInstanceOfSatisfying(BizException.class, ex -> assertThat(ex.getCode()).isEqualTo(10009));
    }

    @Test @DisplayName("旧MinIO自定义元数据头大小写统一，摘要和上传所有权可正确读取")
    void normalizesLegacyMetadataHeaderCase() {
        given(client.headObject(any(HeadObjectRequest.class))).willReturn(HeadObjectResponse.builder().contentLength(3L)
                .metadata(Map.of("Sha256", "a".repeat(64), "Upload-Id", "upload", "Size", "3")).build());
        var storage = new S3StorageServiceImpl(client, presigner, properties());
        assertThat(storage.metadata("tmp/upload/upload/package.zip").attributes())
                .containsExactlyInAnyOrderEntriesOf(Map.of("sha256", "a".repeat(64), "upload-id", "upload", "size", "3"));
    }

    @Test @DisplayName("同名不同大小写元数据含冲突值时拒绝使用，防止错误判定对象归属")
    void rejectsConflictingMetadataHeaderValues() {
        given(client.headObject(any(HeadObjectRequest.class))).willReturn(HeadObjectResponse.builder().contentLength(3L)
                .metadata(Map.of("Upload-Id", "one", "upload-id", "other")).build());
        var storage = new S3StorageServiceImpl(client, presigner, properties());
        assertThatThrownBy(() -> storage.metadata("tmp/upload/upload/package.zip"))
                .isInstanceOfSatisfying(BizException.class, error -> assertThat(error.getCode()).isEqualTo(10009));
    }

    @Test
    @DisplayName("真实 SDK 签名使用外部地址与五分钟有效期")
    void signsExternalEndpoint() {
        var properties = properties();
        properties.setEndpoint("http://internal-minio:9000");
        properties.setPublicEndpoint("https://objects.example.com");
        var config = new S3Config();
        try (var signer = config.storageS3Presigner(properties,
                StaticCredentialsProvider.create(AwsBasicCredentials.create("test", "test-secret")))) {
            var storage = new S3StorageServiceImpl(client, signer, properties);
            var url = storage.presign("pkg/a/1.0.0/package.zip", "a-1.0.0.zip");
            assertThat(url.getHost()).isEqualTo("objects.example.com");
            assertThat(url.getRawQuery()).contains("X-Amz-Expires=300");
            assertThat(url.getPath()).isEqualTo("/skillhub/pkg/a/1.0.0/package.zip");
        }
    }

    @Test
    @DisplayName("路径规则拒绝目录穿越及绝对路径")
    void validatesPaths() {
        assertThat(StorageKeyBuilder.packageKey("a", "1.0.0")).isEqualTo("pkg/a/1.0.0/package.zip");
        for (String key : new String[]{"../a", "/pkg/a", "pkg//a", "pkg/a\\b", "pkg/%2e%2e/a", "pkg/a\n"}) {
            assertThatThrownBy(() -> StorageKeyBuilder.validateKey(key)).isInstanceOf(BizException.class);
        }
    }
}
