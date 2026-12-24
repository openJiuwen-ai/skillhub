package com.openjiuwen.common.storage;

import com.openjiuwen.common.error.BizException;
import com.openjiuwen.common.error.CommonErrorCode;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.http.ContentDisposition;
import org.springframework.stereotype.Service;
import software.amazon.awssdk.core.exception.SdkException;
import software.amazon.awssdk.core.sync.RequestBody;
import software.amazon.awssdk.services.s3.S3Client;
import software.amazon.awssdk.services.s3.model.*;
import software.amazon.awssdk.services.s3.presigner.S3Presigner;
import software.amazon.awssdk.services.s3.presigner.model.GetObjectPresignRequest;

import java.io.IOException;
import java.io.InputStream;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.util.Map;
import java.util.Objects;
import java.util.HashMap;
import java.util.Locale;

/** S3/MinIO适配器。固定Key条件写与服务端独立目标写分开，不允许从旧路径恢复覆盖权限。 */
@Service
@Slf4j
@RequiredArgsConstructor
@ConditionalOnProperty(name = "skillhub.storage.enabled", havingValue = "true")
public class S3StorageServiceImpl implements StorageService {
    private final S3Client storageS3Client;
    private final S3Presigner storageS3Presigner;
    private final StorageProperties properties;

    /** {@inheritDoc} */
    @Override
    public void upload(String key, InputStream input, long size, String contentType, Map<String, String> metadata) {
        StorageKeyBuilder.validateKey(key);
        put(key, input, size, contentType, metadata, true);
    }

    /** 新上传目标必须消费一次许可，不能把任意已持久化路径变为普通可覆盖PUT。 */
    @Override
    public void uploadFresh(StorageWriteScope.Target target, InputStream input, long size, String contentType, Map<String, String> metadata) {
        String key = Objects.requireNonNull(target, "全新目标不能为空").claim();
        put(StorageKeyBuilder.validateKey(key), input, size, contentType, metadata, false);
    }

    /** 固定路径保留原子条件写；只有独立命名空间的一次目标使用兼容旧MinIO的普通PUT。 */
    private void put(String key, InputStream input, long size, String contentType, Map<String, String> metadata, boolean conditional) {
        Objects.requireNonNull(input, "文件流不能为空");
        if (size < 0 || contentType == null || contentType.isBlank()) {
            throw new BizException(CommonErrorCode.PARAM_INVALID);
        }
        try {
            // SDK 2.25 尚无类型化 ifNoneMatch，通过请求头实现原子的 create-only。
            var request = PutObjectRequest.builder().bucket(properties.getBucket()).key(key)
                    .contentLength(size).contentType(contentType).metadata(metadata == null ? Map.of() : Map.copyOf(metadata));
            if (conditional) request.overrideConfiguration(c -> c.putHeader("If-None-Match", "*"));
            storageS3Client.putObject(request.build(), RequestBody.fromInputStream(input, size));
        } catch (SdkException ex) {
            throw failure(conditional ? "upload" : "fresh-upload", ex);
        }
    }

    /** {@inheritDoc} */
    @Override
    public StorageMetadata metadata(String key) {
        StorageKeyBuilder.validateKey(key);
        try {
            var result = storageS3Client.headObject(HeadObjectRequest.builder().bucket(properties.getBucket()).key(key).build());
            return new StorageMetadata(result.contentLength(), result.contentType(), result.eTag(), result.lastModified(), normalizeMetadata(result.metadata()));
        } catch (SdkException ex) {
            throw failure("head", ex);
        }
    }

    /** {@inheritDoc} */
    @Override
    public boolean exists(String key) {
        try {
            metadata(key);
            return true;
        } catch (BizException ex) {
            if (ex.getCode() == CommonErrorCode.NOT_FOUND.getCode()) {
                return false;
            }
            throw ex;
        }
    }

    /** {@inheritDoc} */
    @Override
    public InputStream open(String key, String range) {
        StorageKeyBuilder.validateKey(key);
        try {
            return storageS3Client.getObject(GetObjectRequest.builder().bucket(properties.getBucket()).key(key).range(range).build());
        } catch (SdkException ex) {
            throw failure("get", ex);
        }
    }

    /** {@inheritDoc} */
    @Override
    public void delete(String key) {
        StorageKeyBuilder.validateKey(key);
        try {
            storageS3Client.deleteObject(DeleteObjectRequest.builder().bucket(properties.getBucket()).key(key).build());
        } catch (SdkException ex) {
            throw failure("delete", ex);
        }
    }

    /** {@inheritDoc} */
    @Override
    public void copy(String sourceKey, String targetKey, Map<String, String> metadata) {
        var source = metadata(sourceKey);
        // 使用流式条件 PUT，CopyObject 无法在该 SDK 中可靠保护已存在的目标。
        try (InputStream input = open(sourceKey, null)) {
            upload(targetKey, input, source.size(), source.contentType(), metadata);
        } catch (IOException ex) {
            throw new BizException(CommonErrorCode.SERVICE_UNAVAILABLE, "对象流关闭失败");
        }
    }

    /** {@inheritDoc} */
    @Override
    public URI presign(String key, String downloadName) {
        StorageKeyBuilder.validateKey(key);
        if (downloadName == null || !downloadName.matches("[A-Za-z0-9._-]{1,200}")) {
            throw new BizException(CommonErrorCode.PARAM_INVALID, "下载文件名不合法");
        }
        try {
            var request = GetObjectRequest.builder().bucket(properties.getBucket()).key(key)
                    .responseContentDisposition(ContentDisposition.attachment().filename(downloadName, StandardCharsets.UTF_8).build().toString())
                    .build();
            return storageS3Presigner.presignGetObject(GetObjectPresignRequest.builder()
                    .signatureDuration(properties.getPresignTtl()).getObjectRequest(request).build()).url().toURI();
        } catch (SdkException | java.net.URISyntaxException ex) {
            log.warn("对象存储签名失败 exceptionType={}", ex.getClass().getSimpleName());
            throw new BizException(CommonErrorCode.SERVICE_UNAVAILABLE, "下载链接签发失败");
        }
    }

    /** {@inheritDoc} */
    @Override
    public StoragePage list(String prefix, String cursor) {
        if (prefix == null) {
            throw new BizException(CommonErrorCode.PARAM_INVALID);
        }
        StorageKeyBuilder.validateKey(prefix.endsWith("/") ? prefix.substring(0, prefix.length() - 1) : prefix);
        try {
            var result = storageS3Client.listObjectsV2(ListObjectsV2Request.builder().bucket(properties.getBucket())
                    .prefix(prefix).continuationToken(cursor).maxKeys(1000).build());
            return new StoragePage(result.contents().stream().map(S3Object::key).toList(), result.nextContinuationToken());
        } catch (SdkException ex) {
            throw failure("list", ex);
        }
    }

    /** 旧MinIO返回Sha256/Upload-Id等HTTP头大小写形式；公共属性统一为小写，冲突值拒绝使用。 */
    private Map<String, String> normalizeMetadata(Map<String, String> source) {
        Map<String, String> normalized = new HashMap<>();
        source.forEach((key, value) -> {
            String previous = normalized.putIfAbsent(key.toLowerCase(Locale.ROOT), value);
            if (previous != null && !previous.equals(value)) {
                throw new BizException(CommonErrorCode.SERVICE_UNAVAILABLE, "对象元数据字段存在冲突");
            }
        });
        return normalized;
    }

    /** 区分对象缺失、条件冲突和依赖故障，禁止把服务故障误报为不存在。 */
    private BizException failure(String operation, SdkException ex) {
        if (ex instanceof S3Exception s3) {
            if (s3.statusCode() == 404) {
                // 旧MinIO会在新对象的条件PUT上返回404；上传失败不能伪装成业务资产不存在。
                // 必须保留If-None-Match，禁止在此回退为无条件PUT或HEAD后PUT。
                if ("upload".equals(operation) || "fresh-upload".equals(operation)) {
                    log.warn("对象存储防覆盖写入失败 operation={} status={}", operation, s3.statusCode());
                    return new BizException(CommonErrorCode.SERVICE_UNAVAILABLE, "upload".equals(operation)
                            ? "对象存储防覆盖写入失败，请检查桶配置及MinIO条件写入兼容性" : "对象存储上传失败，请检查桶配置");
                }
                return new BizException(CommonErrorCode.NOT_FOUND);
            }
            // 旧MinIO对已存在对象可能使用304；仅条件上传将其解释为冲突，不重试写入。
            if (s3.statusCode() == 409 || s3.statusCode() == 412 || ("upload".equals(operation) && s3.statusCode() == 304)) {
                return new BizException(CommonErrorCode.VERSION_EXISTS);
            }
        }
        // SDK 异常文本可能含端点或凭证，日志只记录操作及类型。
        log.warn("对象存储操作失败 operation={} exceptionType={}", operation, ex.getClass().getSimpleName());
        return new BizException(CommonErrorCode.SERVICE_UNAVAILABLE, "对象存储暂不可用");
    }
}
