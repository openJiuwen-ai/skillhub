package com.openjiuwen.iam.access;

import com.openjiuwen.common.enums.AssetAccessAction;
import com.openjiuwen.common.security.ArtifactAccessEvaluator;
import com.openjiuwen.common.security.ArtifactPrincipal;
import com.openjiuwen.common.security.AssetAccessEvaluator;
import com.openjiuwen.common.data.entity.MarketAssetVersions;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;

/** 旧制品访问契约的兼容适配器，全部规则委托统一服务，此处不另写状态或授权分支。 */
@Service
@RequiredArgsConstructor
public class AccessEvaluator implements ArtifactAccessEvaluator {
    /** 市场、群组、文件与下载共用的业务入口。 */
    private final AssetAccessEvaluator evaluator;

    /** 使用统一 DOWNLOAD 动作解析版本，保持现有制品接口契约不变。 */
    @Override
    public MarketAssetVersions decide(ArtifactPrincipal principal, String assetId, String versionId) {
        return evaluator.decide(principal, AssetAccessAction.DOWNLOAD, assetId, versionId).targetVersion();
    }
}
