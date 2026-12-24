package com.openjiuwen.common.publication;

/**
 * 版本删除事务事件；各模块仅清理自己归属的关系，并由治理模块保留删除审计。
 * @param assetId 删除前的资产ID
 * @param versionId 删除的版本ID
 * @param name 包名快照
 * @param displayName 显示名快照
 * @param version 版本号快照
 * @param assetDeleted 是否删除了最后版本及资产
 * @param operatorId 人工删除的可信登录操作者ID；后台草稿清理为空，不以发布者冒充操作者
 * @param draftCleanup 是否由后台过期草稿任务触发，审计使用system来源且不伪造操作者
 */
public record VersionDeletedEvent(String assetId, String versionId, String name, String displayName,
        String version, boolean assetDeleted, String operatorId, boolean draftCleanup) {
    /** 保留人工删除事件构造契约，默认仍是API人工删除。 */
    public VersionDeletedEvent(String assetId, String versionId, String name, String displayName,
            String version, boolean assetDeleted, String operatorId) {
        this(assetId, versionId, name, displayName, version, assetDeleted, operatorId, false);
    }
}
