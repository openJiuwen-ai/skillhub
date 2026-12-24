package com.openjiuwen.marketplace.service.impl;

import com.baomidou.mybatisplus.extension.service.impl.ServiceImpl;
import com.openjiuwen.common.data.entity.MarketAssets;
import com.openjiuwen.common.data.mapper.MarketAssetsMapper;
import com.openjiuwen.common.data.service.MarketAssetsService;
import org.springframework.stereotype.Service;
import java.util.List;
import java.util.Objects;
import com.baomidou.mybatisplus.core.metadata.IPage;
import com.openjiuwen.common.data.query.MarketAssetCriteria;
import com.openjiuwen.common.error.BizException;
import com.openjiuwen.common.error.CommonErrorCode;
import com.openjiuwen.common.enums.ModerationStatus;
import com.openjiuwen.common.enums.PublishResult;

/**
 * 资产主表；只存标识与归属，不落审核/统计/群组派生列；展示信息读包内 manifest 服务实现。
 */
@Service
public class MarketAssetsServiceImpl extends ServiceImpl<MarketAssetsMapper, MarketAssets> implements MarketAssetsService {
    /** 共享资产表的行锁仍由唯一写归属模块实现，不允许无事务调用。 */
    @Override
    public MarketAssets findForUpdate(String assetId) {
        if (!org.springframework.transaction.support.TransactionSynchronizationManager.isActualTransactionActive()) {
            throw new IllegalStateException("资产行锁查询需要活动事务");
        }
        return baseMapper.selectForUpdate(Objects.requireNonNull(assetId, "assetId"));
    }
    /** 市场查询使用完整数据库分页，不复用固定LIMIT 50的检索候选方法。 */
    @Override public IPage<MarketAssets> findMarketPage(IPage<MarketAssets> page, MarketAssetCriteria criteria) {
        return baseMapper.selectMarketPage(Objects.requireNonNull(page), Objects.requireNonNull(criteria));
    }

    /** 草稿分页的发布者必须来自已校验身份，缺少主体时不能退化成全库查询。 */
    @Override public IPage<MarketAssets> findDraftPage(IPage<MarketAssets> page, MarketAssetCriteria criteria, String publisherId) {
        if (publisherId == null || publisherId.isBlank() || publisherId.length() > 50) {
            throw new BizException(CommonErrorCode.UNAUTHORIZED);
        }
        return baseMapper.selectDraftPage(Objects.requireNonNull(page), Objects.requireNonNull(criteria), publisherId,
                ModerationStatus.DRAFT.getCode(), PublishResult.PENDING.getCode());
    }

    /** 管理标记只能由可信角色产生，缺少登录者不能退化成全库废弃资产查询。 */
    @Override public IPage<MarketAssets> findDeprecatedPage(IPage<MarketAssets> page, MarketAssetCriteria criteria,
            String publisherId, boolean administrator) {
        if (publisherId == null || publisherId.isBlank() || publisherId.length() > 50) {
            throw new BizException(CommonErrorCode.UNAUTHORIZED);
        }
        return baseMapper.selectDeprecatedPage(Objects.requireNonNull(page), Objects.requireNonNull(criteria), publisherId, administrator);
    }

    /** 空召回直接返回，限制IN规模并禁止把空候选解释为全库查询。 */
    @Override public List<MarketAssets> findMarketCandidates(MarketAssetCriteria criteria, List<String> assetIds) {
        Objects.requireNonNull(criteria); Objects.requireNonNull(assetIds);
        if (assetIds.size() > 50) throw new BizException(CommonErrorCode.PARAM_INVALID, "市场召回候选超过50条");
        if (assetIds.isEmpty()) return List.of();
        return baseMapper.selectMarketCandidates(criteria, assetIds);
    }
    /** 将游标读取统一交给本表唯一归属的Mapper。 */
    @Override public List<String> findIndexAssetIds(String afterId) {
        return baseMapper.findIndexAssetIds(afterId);
    }
    /** 固定ESCAPE字符避免依赖MySQL反斜杠模式，SQL及关联状态检查统一在Mapper XML中。 */
    @Override
    public List<MarketAssets> findSearchFallbackCandidates(String keyword, String assetType, String visibility, String categoryId) {
        Objects.requireNonNull(keyword, "keyword");
        String literal = "%" + keyword.replace("!", "!!").replace("%", "!%").replace("_", "!_") + "%";
        return baseMapper.findSearchFallbackCandidates(literal, assetType, visibility, categoryId);
    }
}
