package com.openjiuwen.common.security;

import com.openjiuwen.common.data.entity.MarketAssetVersions;

/** 制品访问兼容契约，统一委托 AssetAccessEvaluator 的 DOWNLOAD 动作，其他读取使用新契约。 */
public interface ArtifactAccessEvaluator {
    /** 解析可下载版本，versionId 可空；私有未授权404，下架410，无有效版本404。 */
    MarketAssetVersions decide(ArtifactPrincipal principal, String assetId, String versionId);
}
