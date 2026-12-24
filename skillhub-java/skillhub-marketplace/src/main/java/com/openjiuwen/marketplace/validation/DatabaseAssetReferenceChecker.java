package com.openjiuwen.marketplace.validation;

import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import com.openjiuwen.common.enums.AssetType;
import com.openjiuwen.common.enums.Lifecycle;
import com.openjiuwen.common.enums.Visibility;
import com.openjiuwen.common.data.entity.MarketAssets;
import com.openjiuwen.common.data.service.MarketAssetsService;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;

import java.util.*;

/** 按发布者命名空间或公开资产检查引用，只查询主表，不重复实现下载的有效版本解析。 */
@Service
@RequiredArgsConstructor
public class DatabaseAssetReferenceChecker implements AssetReferenceChecker {
    private final MarketAssetsService assets;

    /** 一次查询收集引用，拒绝不存在、歧义或不可见的专家/技能名称。 */
    @Override
    public void check(String publisherId, List<String> agents, List<String> skills) {
        Set<String> names = new HashSet<>(agents);
        names.addAll(skills);
        if (names.isEmpty()) return;
        var query = Wrappers.<MarketAssets>lambdaQuery().in(MarketAssets::getName, names)
                .in(MarketAssets::getLifecycle, Lifecycle.PUBLISHED.getCode(), Lifecycle.DRAFT.getCode())
                .and(q -> {
                    q.eq(MarketAssets::getVisibility, Visibility.PUBLIC.getCode())
                            .eq(MarketAssets::getLifecycle, Lifecycle.PUBLISHED.getCode());
                    if (publisherId != null) q.or().eq(MarketAssets::getPublisherId, publisherId);
                });
        var candidates = assets.list(query);
        for (String name : names) {
            Set<String> types = agents.contains(name) ? Set.of(AssetType.AGENT_TEMPLATE.getCode())
                    : Set.of(AssetType.SKILL.getCode(), AssetType.SWARM_SKILL.getCode());
            var matches = candidates.stream().filter(a -> name.equals(a.getName()) && types.contains(a.getAssetType())).toList();
            long own = publisherId == null ? 0 : matches.stream().filter(a -> publisherId.equals(a.getPublisherId())).count();
            if (own != 1 && (own > 1 || matches.size() != 1)) {
                throw PackageArchive.invalid("ASSET_REFERENCE", "manifest.json", agents.contains(name) ? "agents" : "skills",
                        "引用的资产不存在、不可见或名称不唯一");
            }
        }
    }
}
