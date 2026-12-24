package com.openjiuwen.marketplace.lifecycle;

import java.time.LocalDateTime;

/**
 * 数据库整体删除回执；MinIO按保护期异步清理，索引由提交后事件更新。
 * @param assetId 已删除资产ID
 * @param deleted 数据库已整体删除，不代表外部存储清理已经完成
 * @param deletedVersionCount 已删除的全部版本数量
 * @param storageCleanupScheduled 是否已登记版本ZIP和图标的延迟清理
 * @param storageCleanupAfter 所有本次登记对象保护期结束的最晚时间，无版本时为空
 */
public record AssetDeleteResponse(String assetId, boolean deleted, int deletedVersionCount,
                                   boolean storageCleanupScheduled, LocalDateTime storageCleanupAfter) {
}
