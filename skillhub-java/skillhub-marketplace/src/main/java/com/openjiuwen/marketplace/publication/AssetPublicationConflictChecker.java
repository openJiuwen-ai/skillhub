package com.openjiuwen.marketplace.publication;

import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import com.openjiuwen.common.data.entity.MarketAssetVersions;
import com.openjiuwen.common.data.entity.MarketAssets;
import com.openjiuwen.common.data.service.MarketAssetVersionsService;
import com.openjiuwen.common.data.service.MarketAssetsService;
import com.openjiuwen.common.error.BizException;
import com.openjiuwen.common.error.CommonErrorCode;
import com.openjiuwen.marketplace.validation.PackageValidationResult;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

/** 资产包预校验与发布写入共用的归属查询、全局标识和资产内版本检查。 */
@Component
@RequiredArgsConstructor
public class AssetPublicationConflictChecker {
    private final MarketAssetsService assets;
    private final MarketAssetVersionsService versions;

    /**
     * 查询当前发布者的目标资产；其他发布者的资产和不存在的资产统一返回 404。
     *
     * @param publisherId 可信登录主体的用户 ID
     * @param assetId 已有资产 ID
     * @return 当前发布者的目标资产
     */
    public MarketAssets requireOwnedAsset(String publisherId, String assetId) {
        var asset = assets.getById(assetId);
        if (asset == null || !publisherId.equals(asset.getPublisherId())) {
            throw new BizException(CommonErrorCode.NOT_FOUND);
        }
        return asset;
    }

    /**
     * 新建时检查全局包名，追加时检查同一资产下的版本号。写入口在对应的锁内复查。
     *
     * @param original 已校验归属的目标资产，首次创建时为空
     * @param metadata 从实际 ZIP 解析的元数据
     */
    public void requireAvailable(MarketAssets original, PackageValidationResult metadata) {
        if (original == null) {
            requireNameAvailable(metadata.name(), null);
        } else if (versions.exists(Wrappers.<MarketAssetVersions>lambdaQuery()
                .eq(MarketAssetVersions::getAssetId, original.getAssetId())
                .eq(MarketAssetVersions::getVersion, metadata.version()))) {
            throw new BizException(CommonErrorCode.VERSION_EXISTS);
        }
    }

    /**
     * 检查全局标识占用，任何仍保留的资产记录都参与比较。
     *
     * @param name 资产标识
     * @param excludedAssetId 草稿送审时排除自身，新建时为空
     */
    void requireNameAvailable(String name, String excludedAssetId) {
        if (assets.exists(Wrappers.<MarketAssets>lambdaQuery()
                .eq(MarketAssets::getName, name)
                .ne(excludedAssetId != null, MarketAssets::getAssetId, excludedAssetId))) {
            throw identifierConflict();
        }
    }

    /** 统一预校验和写入时的标识冲突响应。 */
    static BizException identifierConflict() {
        return new BizException(CommonErrorCode.CONFLICT, "资产标识已存在，请选择已有资产或修改包内 plugin.yaml 的 name");
    }
}
