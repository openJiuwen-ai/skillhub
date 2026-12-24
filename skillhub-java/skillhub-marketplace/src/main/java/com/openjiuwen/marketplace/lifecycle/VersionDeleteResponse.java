package com.openjiuwen.marketplace.lifecycle;

import java.time.LocalDateTime;

/**
 * 数据库删除成功结果，不表示ZIP和图标已物理删除；对象保护期内可由运维取回，业务记录不会自动恢复。
 * @param assetId 原资产ID
 * @param versionId 已删除版本ID
 * @param version 已删除版本号
 * @param assetDeleted 是否同时删除了资产
 * @param effectiveVersionId 剩余对外有效版本ID，可空
 * @param effectiveVersion 剩余对外有效版本号，可空
 * @param objectCleanupScheduled 已登记异步对象清理
 * @param objectCleanupAfter 最早物理清理时间，北京时间
 */
public record VersionDeleteResponse(String assetId, String versionId, String version, boolean assetDeleted,
        String effectiveVersionId, String effectiveVersion, boolean objectCleanupScheduled, LocalDateTime objectCleanupAfter) { }
