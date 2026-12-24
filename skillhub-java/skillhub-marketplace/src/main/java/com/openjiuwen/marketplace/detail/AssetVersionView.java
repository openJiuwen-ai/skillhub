package com.openjiuwen.marketplace.detail;

import com.openjiuwen.common.data.entity.MarketAssetVersions;
import com.openjiuwen.common.enums.*;
import com.openjiuwen.common.error.*;
import java.time.LocalDateTime;
import java.util.Objects;

/**
 * 版本公开投影，不暴露对象路径和审核记录明细。
 * @param versionId 版本ID
 * @param version 版本号
 * @param changelog 更新说明
 * @param moderationStatus 审核状态
 * @param publishResult 发布状态
 * @param size 字节数，草稿未填时为0
 * @param sha256 包摘要
 * @param createTime 创建时间，北京时间
 * @param isEffective 是否为本主体当前有效版本
 */
public record AssetVersionView(String versionId, String version, String changelog, ModerationStatus moderationStatus,
        PublishResult publishResult, long size, String sha256, LocalDateTime createTime, boolean isEffective) {
    /** 只映射安全字段；未知持久化状态明确失败，不把坏数据作为正常版本对外返回。 */
    public static AssetVersionView from(MarketAssetVersions source, String effectiveId) {
        if (source == null) return null;
        if (!StringCodeEnums.isValidCode(ModerationStatus.class, source.getModerationStatus())
                || !StringCodeEnums.isValidCode(PublishResult.class, source.getPublishResult())) {
            throw new BizException(CommonErrorCode.BUSINESS_ERROR, "版本状态不合法");
        }
        return new AssetVersionView(source.getVersionId(), source.getVersion(), source.getChangelog(),
                ModerationStatus.fromCode(source.getModerationStatus()), PublishResult.fromCode(source.getPublishResult()),
                Objects.requireNonNullElse(source.getFileSize(), 0L), source.getArtifactSha256(), source.getCreateTime(),
                Objects.equals(source.getVersionId(), effectiveId));
    }
}
