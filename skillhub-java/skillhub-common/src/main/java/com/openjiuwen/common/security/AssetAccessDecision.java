package com.openjiuwen.common.security;

import com.openjiuwen.common.enums.AssetAccessAction;
import com.openjiuwen.common.data.entity.MarketAssetVersions;
import com.openjiuwen.common.data.query.AssetVersionScope;

import java.util.Objects;
import java.util.Set;

/**
 * 资产读取判定结果，仅供内部业务调用，不能直接作为 HTTP 响应暴露实体和对象路径。
 * @param assetId 资产标识
 * @param targetVersion 本次动作操作的版本，可为作者有权查看的非公开版本
 * @param effectiveVersion 授权范围内对外有效的版本，资产未发布或没有有效版本时为空
 * @param versionScope 全版本或指定版本的可信授权范围，供后续版本列表查询复用
 * @param allowedActions 当前目标版本允许执行的读取动作，在线体验永不包含
 * @param canViewAllVersions 由统一权限服务确定的管理查看能力；不能从versionScope.allVersions推断
 */
public record AssetAccessDecision(String assetId, MarketAssetVersions targetVersion,
                                  MarketAssetVersions effectiveVersion, AssetVersionScope versionScope,
                                  Set<AssetAccessAction> allowedActions, boolean canViewAllVersions) {
    /** 只返回已有目标版本的成功结果，并防御性复制动作集合。 */
    public AssetAccessDecision {
        Objects.requireNonNull(assetId, "assetId");
        Objects.requireNonNull(targetVersion, "targetVersion");
        Objects.requireNonNull(versionScope, "versionScope");
        allowedActions = Set.copyOf(allowedActions);
    }

    /** 兼容既有读取调用；未明确授予管理查看能力时，默认不能读取不可用版本。 */
    public AssetAccessDecision(String assetId, MarketAssetVersions targetVersion, MarketAssetVersions effectiveVersion,
                               AssetVersionScope versionScope, Set<AssetAccessAction> allowedActions) {
        this(assetId, targetVersion, effectiveVersion, versionScope, allowedActions, false);
    }

    /** 判断当前目标版本的下载准入，不代表对象已存在或已签发下载链接。 */
    public boolean canDownload() { return allowedActions.contains(AssetAccessAction.DOWNLOAD); }
}
