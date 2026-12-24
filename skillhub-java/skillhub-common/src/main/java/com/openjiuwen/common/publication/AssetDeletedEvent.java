package com.openjiuwen.common.publication;

/**
 * 整体资产物理删除快照；授权和审计归属模块在提交前处理，历史快照及统计流水保留。
 * @param assetId 删除前资产ID
 * @param name 删除前包名
 * @param displayName 删除前显示名称
 * @param deletedVersionCount 本次整体删除的版本数量，可为零
 * @param operatorId 可信登录操作者ID，不使用资产原作者冒充当前操作者
 */
public record AssetDeletedEvent(String assetId, String name, String displayName, int deletedVersionCount,
                                String operatorId) {
}
