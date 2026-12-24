package com.openjiuwen.marketplace.service.impl;

import com.baomidou.mybatisplus.extension.service.impl.ServiceImpl;
import com.openjiuwen.common.data.entity.MarketAssetVersions;
import com.openjiuwen.common.data.mapper.MarketAssetVersionsMapper;
import com.openjiuwen.common.data.service.MarketAssetVersionsService;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import com.openjiuwen.common.constant.PaginationConstants;
import com.openjiuwen.common.enums.ModerationStatus;
import com.openjiuwen.common.enums.PublishResult;
import com.openjiuwen.common.error.BizException;
import com.openjiuwen.common.error.CommonErrorCode;
import com.openjiuwen.common.data.query.AssetVersionScope;
import java.util.Collection;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import com.baomidou.mybatisplus.core.metadata.IPage;

/**
 * 资产版本表；一个资产多版本，按创建时间倒序；只保留“过没过”的 moderation_status，扫描结论在 market_asset_scans 服务实现。
 */
@Service
public class MarketAssetVersionsServiceImpl extends ServiceImpl<MarketAssetVersionsMapper, MarketAssetVersions> implements MarketAssetVersionsService {
    /** 查询草稿候选只读共享版本表，固定有界批量，审核/扫描及资产保护在删除事务内再次检查。 */
    @Override
    public List<String> findExpiredDraftIds(String afterId, java.time.LocalDateTime cutoff, int limit) {
        Objects.requireNonNull(cutoff, "cutoff");
        if (limit < 1 || limit > PaginationConstants.MAX_PAGE_SIZE || (afterId != null && (afterId.isBlank() || afterId.length() > 50))) {
            throw new BizException(CommonErrorCode.PARAM_INVALID, "草稿扫描游标或批量不合法");
        }
        return baseMapper.selectExpiredDraftIds(afterId, cutoff, limit, ModerationStatus.DRAFT.getCode(), PublishResult.PENDING.getCode());
    }

    /** 只在写事务内读取锁定版本，资产锁顺序由业务编排保证。 */
    @Override
    public MarketAssetVersions findForUpdate(String versionId) {
        Objects.requireNonNull(versionId, "versionId");
        if (!TransactionSynchronizationManager.isActualTransactionActive()) {
            throw new IllegalStateException("版本锁定查询必须在事务内执行");
        }
        return baseMapper.selectForUpdate(versionId);
    }

    /** 整体删除采用当前锁定读，禁止在事务外读取或省略资产ID扩大锁范围。 */
    @Override
    public List<MarketAssetVersions> findAllForUpdate(String assetId) {
        if (assetId == null || assetId.isBlank() || assetId.length() > 50) {
            throw new BizException(CommonErrorCode.PARAM_INVALID, "资产ID不能为空且长度不能超过50");
        }
        if (!TransactionSynchronizationManager.isActualTransactionActive()) {
            throw new IllegalStateException("版本集合锁定查询必须在事务内执行");
        }
        return baseMapper.selectAllForUpdate(assetId);
    }

    /** 管理标记与授权范围只能来自资源判定，不能直接绑定HTTP参数。 */
    @Override
    public IPage<MarketAssetVersions> findVisiblePage(IPage<MarketAssetVersions> page, AssetVersionScope scope, boolean includeUnavailable) {
        Objects.requireNonNull(page, "page"); Objects.requireNonNull(scope, "scope");
        if (includeUnavailable && !scope.allVersions()) throw new BizException(CommonErrorCode.PARAM_INVALID, "管理查看范围不完整");
        return baseMapper.selectVisiblePage(page, scope, includeUnavailable,
                ModerationStatus.APPROVED.getCode(), PublishResult.SUCCESS.getCode());
    }

    /** 公共状态编码只从枚举获取，SQL 不另行定义状态值。 */
    @Override
    public List<MarketAssetVersions> findLatestAvailable(List<AssetVersionScope> scopes) {
        Objects.requireNonNull(scopes, "scopes");
        validateBatch(scopes.size());
        if (scopes.isEmpty()) return List.of();
        return baseMapper.selectLatestWithinScopes(scopes, false,
                ModerationStatus.APPROVED.getCode(), PublishResult.SUCCESS.getCode());
    }

    /** 管理查看使用同一排名 SQL，允许查询草稿等状态，不改变对外有效版本。 */
    @Override
    public List<MarketAssetVersions> findLatestForManagement(Collection<String> assetIds) {
        Objects.requireNonNull(assetIds, "assetIds");
        validateBatch(assetIds.size());
        if (assetIds.isEmpty()) return List.of();
        var scopes = assetIds.stream().distinct().map(id -> new AssetVersionScope(id, true, Set.of())).toList();
        return baseMapper.selectLatestWithinScopes(scopes, true,
                ModerationStatus.APPROVED.getCode(), PublishResult.SUCCESS.getCode());
    }

    /** 草稿分页后批量装配版本，使用与草稿分页一致的状态和排序，避免逐资产SQL。 */
    @Override
    public List<MarketAssetVersions> findLatestDrafts(Collection<String> assetIds) {
        Objects.requireNonNull(assetIds, "assetIds");
        validateBatch(assetIds.size());
        if (assetIds.isEmpty()) return List.of();
        return baseMapper.selectLatestDrafts(assetIds, ModerationStatus.DRAFT.getCode(), PublishResult.PENDING.getCode());
    }

    /** 候选查询与公共分页上限对齐，避免无界 IN 列表。 */
    private void validateBatch(int size) {
        if (size > PaginationConstants.MAX_PAGE_SIZE) {
            throw new BizException(CommonErrorCode.PARAM_INVALID, "版本批量查询超过公共分页上限");
        }
    }
}
