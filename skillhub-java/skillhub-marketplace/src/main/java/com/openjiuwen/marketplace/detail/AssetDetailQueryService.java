package com.openjiuwen.marketplace.detail;

import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import com.openjiuwen.marketplace.mapper.AssetDetailStatisticsMapper;
import com.openjiuwen.common.data.entity.*;
import com.openjiuwen.common.data.service.*;
import com.openjiuwen.common.enums.*;
import com.openjiuwen.common.error.*;
import com.openjiuwen.common.result.PageResult;
import com.openjiuwen.common.security.*;
import com.openjiuwen.common.statistics.AssetDownloadStatisticsReader;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import java.math.RoundingMode;
import java.util.*;

/** 详情与版本列表只读编排；同一事务内复用统一准入及版本结果，不调用MinIO或外部检索。 */
@Service
@RequiredArgsConstructor
public class AssetDetailQueryService {
    /** 可信读取权限和唯一有效版本判定。 */
    private final AssetAccessEvaluator access;
    /** 共享资产及版本表契约，均不直接依赖其他模块实现。 */
    private final MarketAssetsService assets;
    private final MarketAssetVersionsService versions;
    /** 分类与发布者公开展示信息。 */
    private final MarketCategoriesService categories;
    private final UsersService users;
    /** 本模块私有表统计与下载归属模块的只读统计契约。 */
    private final AssetDetailStatisticsMapper statistics;
    private final AssetDownloadStatisticsReader downloads;

    /** 先准入后聚合；匿名不查个人用户关系，不因管理员管理查看而授予下载权。 */
    @Transactional(readOnly = true)
    public AssetDetailResponse detail(ArtifactPrincipal principal, String assetId) {
        var decision = access.decide(Objects.requireNonNull(principal), AssetAccessAction.VIEW, assetId, null);
        var asset = assets.getById(assetId);
        if (asset == null || !StringCodeEnums.isValidCode(AssetType.class, asset.getAssetType())) throw new BizException(CommonErrorCode.NOT_FOUND);
        // 群组密钥的consumerId可能是创建者，不能据此读取创建者的个人互动状态。
        String userId = principal.groupId() == null && principal.consumerType() == ConsumerType.USER ? principal.userId() : null;
        var local = statistics.selectStatistics(assetId, userId);
        var download = downloads.read(assetId, userId);
        // 仅投影资产表已有展示快照；缺失的分类或用户名称保留空值，不读取ZIP正文。
        var category = asset.getCategoryId() == null ? null : categories.getById(asset.getCategoryId());
        var publisher = asset.getPublisherId() == null ? null : users.getById(asset.getPublisherId());
        var tags = Arrays.stream(Objects.toString(asset.getTags(), "").split("[,，]")).map(String::strip).filter(t -> !t.isEmpty()).distinct().toList();
        var info = new AssetDetailResponse.AssetInfo(assetId, asset.getName(), asset.getDisplayName(), asset.getDescription(),
                AssetType.fromCode(asset.getAssetType()), asset.getCategoryId(), category == null ? null : category.getName(), tags,
                asset.getPublisherId(), publisher == null ? null : publisher.getName(), Visibility.fromCode(asset.getVisibility()),
                Lifecycle.fromCode(asset.getLifecycle()), asset.getCreateTime(), asset.getUpdateTime());
        String effectiveId = decision.effectiveVersion() == null ? null : decision.effectiveVersion().getVersionId();
        // 管理查看能力与下载准入分别使用；统计不关联明细，防止多表乘积重复计数。
        var abilities = new AssetDetailResponse.ReadPermissions(decision.canDownload(),
                decision.allowedActions().contains(AssetAccessAction.LIST_FILES), decision.allowedActions().contains(AssetAccessAction.PREVIEW),
                decision.canViewAllVersions(), false);
        var counts = new AssetDetailResponse.Statistics(local.getLikeCount(), local.getStarCount(), local.getReviewCount(),
                local.getAverageScore() == null ? null : local.getAverageScore().setScale(2, RoundingMode.HALF_UP),
                download.requestCount(), local.getViewCount());
        var state = new AssetDetailResponse.CurrentUser(userId != null, userId != null && local.isLiked(),
                userId != null && local.isStarred(), userId != null && download.downloadedByUser());
        return new AssetDetailResponse(info, AssetVersionView.from(decision.targetVersion(), effectiveId),
                AssetVersionView.from(decision.effectiveVersion(), effectiveId), abilities, counts, state);
    }

    /** 授权范围与管理查看标记分别使用，筛选先于COUNT/LIMIT，保留创建时间倒序及稳定ID排序。 */
    @Transactional(readOnly = true)
    public PageResult<AssetVersionView> versions(ArtifactPrincipal principal, String assetId, AssetVersionPageQuery query) {
        Objects.requireNonNull(query).validateOffset();
        var decision = access.decide(Objects.requireNonNull(principal), AssetAccessAction.VIEW, assetId, null);
        var page = versions.findVisiblePage(new Page<MarketAssetVersions>(query.number(), query.size()),
                decision.versionScope(), decision.canViewAllVersions());
        String effectiveId = decision.effectiveVersion() == null ? null : decision.effectiveVersion().getVersionId();
        var rows = page.getRecords().stream().map(version -> AssetVersionView.from(version, effectiveId)).toList();
        return PageResult.of(rows, page.getTotal(), query.number(), query.size());
    }
}
