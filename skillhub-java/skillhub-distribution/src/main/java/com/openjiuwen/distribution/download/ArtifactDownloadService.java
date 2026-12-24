package com.openjiuwen.distribution.download;

import com.openjiuwen.common.enums.DownloadSource;
import com.openjiuwen.common.error.BizException;
import com.openjiuwen.common.error.CommonErrorCode;
import com.openjiuwen.common.security.ArtifactPrincipal;
import com.openjiuwen.common.security.ArtifactAccessEvaluator;
import com.openjiuwen.common.storage.StorageKeyBuilder;
import com.openjiuwen.common.storage.StorageService;
import com.openjiuwen.common.data.entity.MarketAssetVersions;
import com.openjiuwen.distribution.entity.DownloadEvents;
import com.openjiuwen.distribution.service.DownloadEventsService;
import lombok.RequiredArgsConstructor;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Service;

import java.time.LocalDateTime;
import com.openjiuwen.common.constant.TimeConstants;

/** 下载业务编排。元数据只读，正式下载记录请求流水，文件传输交由存储层。 */
@Service
@RequiredArgsConstructor
@ConditionalOnProperty(name = "skillhub.storage.enabled", havingValue = "true")
public class ArtifactDownloadService {
    private final ArtifactAccessEvaluator accessEvaluator;
    private final StorageService storage;
    private final DownloadEventsService events;
    private final ArtifactRateLimiter limiter;

    /** 鉴权并查询 expected 元数据，不读取整包、不签名、不记录下载流水。 */
    public ArtifactMeta meta(ArtifactPrincipal principal, String assetId, String versionId, String ip) {
        limiter.check(principal, ip);
        var version = accessEvaluator.decide(principal, assetId, versionId);
        validate(version);
        return new ArtifactMeta(assetId, version.getVersionId(), version.getVersion(), version.getFileSize(), version.getArtifactSha256());
    }

    /** 正式下载前重新鉴权并检查对象，再追加一次下载请求流水。 */
    public MarketAssetVersions prepare(ArtifactPrincipal principal, String assetId, String versionId,
                                       DownloadSource source, String ip) {
        limiter.check(principal, ip);
        var version = accessEvaluator.decide(principal, assetId, versionId);
        validate(version);
        storage.metadata(version.getFilePath());
        var event = DownloadEvents.builder().assetId(assetId).versionId(version.getVersionId())
                .consumerType(principal.consumerType().getCode()).consumerId(principal.consumerId())
                .source(source.getCode()).ip(ip).createTime(LocalDateTime.now(TimeConstants.ZONE)).build();
        // duration_ms 保持空值，签名接口耗时不能代表客户端实际下载耗时。
        if (!events.save(event)) {
            throw new BizException(CommonErrorCode.INTERNAL_ERROR, "下载请求记录失败");
        }
        return version;
    }

    /** 校验已持久化的制品元数据，禁止从数据库脏路径读取其他对象。 */
    private void validate(MarketAssetVersions version) {
        if (!StorageKeyBuilder.matchesPackage(version.getAssetId(), version.getVersion(), version.getFilePath())
                || version.getFileSize() == null || version.getFileSize() <= 0
                || version.getArtifactSha256() == null || !version.getArtifactSha256().matches("[a-fA-F0-9]{64}")) {
            throw new BizException(CommonErrorCode.BUSINESS_ERROR, "制品元数据不完整，请重新发布");
        }
    }
}
