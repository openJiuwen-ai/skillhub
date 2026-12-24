package com.openjiuwen.marketplace.market;

import com.openjiuwen.common.enums.Visibility;
import com.openjiuwen.common.enums.ConsumerType;
import com.openjiuwen.common.error.BizException;
import com.openjiuwen.common.error.CommonErrorCode;
import com.openjiuwen.common.search.*;
import com.openjiuwen.common.security.ArtifactPrincipal;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import java.util.Objects;

/** 正常市场匿名查询，草稿及废弃资产按可信主体直查数据库；复用既有检索。 */
@Service
@RequiredArgsConstructor
public class MarketAssetQueryService {
    /** common声明的公开市场检索门面，具体客户端位于distribution。 */
    private final AssetSearchService search;
    /** 外部召回完成后才进入本地只读事务。 */
    private final MarketAssetReadService reads;

    /** 匿名公开列表入口；草稿请求会在带主体入口被拒绝，不能借匿名入口绕过登录。 */
    public MarketAssetPage list(MarketAssetQuery query) {
        return list(ArtifactPrincipal.anonymous(), query);
    }

    /** 已校验身份的查询入口；草稿只采用可信用户ID，正常市场继续固定公开范围。 */
    public MarketAssetPage list(ArtifactPrincipal principal, MarketAssetQuery query) {
        Objects.requireNonNull(query); query.validateMode();
        if ((query.isDraft() || query.isDeprecated()) && (principal == null || principal.userId() == null || principal.groupId() != null
                || principal.consumerType() != ConsumerType.USER)) {
            throw new BizException(principal != null && principal.groupId() != null
                    ? CommonErrorCode.FORBIDDEN : CommonErrorCode.UNAUTHORIZED);
        }
        return Objects.requireNonNull(selectPage(principal, query), "资产列表查询结果不能为空");
    }

    /** 管理列表不调用公开检索；正常市场保持公开范围、召回顺序及SQL降级语义。 */
    private MarketAssetPage selectPage(ArtifactPrincipal principal, MarketAssetQuery query) {
        if (query.isDraft()) return reads.drafts(principal, query);
        if (query.isDeprecated()) return reads.deprecated(principal, query);
        String keyword = query.normalizedKeyword();
        if (keyword == null) return reads.database(query, false);
        var result = search.searchMarket(new SearchQuery(keyword, new SearchFilter(query.getAssetType(), Visibility.PUBLIC, query.getCategoryId())));
        if (result.sqlFallbackRequired()) return reads.database(query, true);
        return reads.candidates(query, result.hits().stream().map(AssetSearchResult.Hit::assetId).distinct().limit(50).toList(), result.degraded());
    }
}
