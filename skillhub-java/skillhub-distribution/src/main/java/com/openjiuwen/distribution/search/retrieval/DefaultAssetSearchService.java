package com.openjiuwen.distribution.search.retrieval;

import com.openjiuwen.distribution.search.model.RecallHit;
import com.openjiuwen.common.data.entity.MarketAssets;
import com.openjiuwen.common.data.service.MarketAssetsService;
import com.openjiuwen.common.enums.*;
import com.openjiuwen.common.error.*;
import com.openjiuwen.common.search.*;
import com.openjiuwen.common.security.*;
import lombok.RequiredArgsConstructor;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.stereotype.Service;
import java.util.*;

/** 跨模块门面实现：只读共享表，候选批量回表校验，不把Milvus标量当作权限事实。 */
@Service
@RequiredArgsConstructor
public class DefaultAssetSearchService implements AssetSearchService {
    private final ObjectProvider<HybridSearchService> hybrid;
    private final MarketAssetsService assets;
    private final AssetAccessEvaluator access;
    /** 功能关闭或双路不可用时LIKE兜底，所有路径执行同一有效版本及权限校验。 */
    @Override public AssetSearchResult search(ArtifactPrincipal principal, SearchQuery query) {
        if (principal == null || query == null) throw new BizException(CommonErrorCode.PARAM_INVALID);
        var recall = recall(query);
        List<RecallHit> hits = recall.fallbackRequired() ? fallback(query) : recall.hits();
        return authorize(principal, query, hits, recall.degraded());
    }
    /** 市场公开范围不因作者、管理员或群组凭据放宽；空召回保持空，不擅自走LIKE扩大范围。 */
    @Override public AssetSearchResult searchMarket(SearchQuery query) {
        if (query == null || query.filter().visibility() != Visibility.PUBLIC) throw new BizException(CommonErrorCode.PARAM_INVALID);
        var recall = recall(query);
        if (recall.fallbackRequired()) return new AssetSearchResult(List.of(), true, true);
        return authorize(ArtifactPrincipal.anonymous(), query, recall.hits(), recall.degraded());
    }
    /** 唯一召回入口保留单路和双路失败信息，兼容关闭检索的部署。 */
    private HybridSearchService.RecallResult recall(SearchQuery query) {
        var client = hybrid.getIfAvailable();
        return client == null ? new HybridSearchService.RecallResult(List.of(), true, true) : client.recall(query);
    }
    /** 统一候选回表及版本准入；先按资产ID去重、有界，再保持首次融合顺序。 */
    private AssetSearchResult authorize(ArtifactPrincipal principal, SearchQuery query, List<RecallHit> hits, boolean degraded) {
        Map<String, RecallHit> ordered = new LinkedHashMap<>();
        for (var hit : hits) { if (ordered.size() >= 50) break; ordered.putIfAbsent(hit.assetId(), hit); }
        var ids = List.copyOf(ordered.keySet());
        if (ids.isEmpty()) return new AssetSearchResult(List.of(), degraded);
        var decisions = access.decideBatch(principal, AssetAccessAction.VIEW, ids);
        Map<String, MarketAssets> fresh = new HashMap<>(); assets.listByIds(ids).forEach(asset -> fresh.put(asset.getAssetId(), asset));
        var result = new ArrayList<AssetSearchResult.Hit>(); var filter = query.filter();
        for (var hit : ordered.values()) {
            var decision = decisions.get(hit.assetId()); var asset = fresh.get(hit.assetId());
            if (asset == null || decision == null || decision.effectiveVersion() == null
                    || !Lifecycle.PUBLISHED.getCode().equals(asset.getLifecycle())
                    || filter.assetType() != null && !filter.assetType().getCode().equals(asset.getAssetType())
                    || filter.visibility() != null && !filter.visibility().getCode().equals(asset.getVisibility())
                    || filter.categoryId() != null && !filter.categoryId().equals(asset.getCategoryId())) continue;
            var version = decision.effectiveVersion();
            if (!ModerationStatus.APPROVED.getCode().equals(version.getModerationStatus())
                    || !PublishResult.SUCCESS.getCode().equals(version.getPublishResult())) continue;
            result.add(new AssetSearchResult.Hit(hit.assetId(), version.getVersionId(), hit.score()));
        }
        return new AssetSearchResult(result, degraded);
    }
    /** 只拼接固定SQL结构，检索文本使用绑定参数，百分号和下划线按普通字符搜索。 */
    private List<RecallHit> fallback(SearchQuery query) {
        var filter = query.filter();
        return assets.findSearchFallbackCandidates(query.text(), filter.assetType() == null ? null : filter.assetType().getCode(),
                filter.visibility() == null ? null : filter.visibility().getCode(), filter.categoryId()).stream()
                .map(asset -> new RecallHit(asset.getAssetId(), 0)).toList();
    }
}
