package com.openjiuwen.distribution.search.index;

import com.openjiuwen.distribution.search.config.SearchProperties;
import com.openjiuwen.distribution.search.model.SearchDocument;
import com.openjiuwen.common.data.entity.*;
import com.openjiuwen.common.data.query.AssetVersionScope;
import com.openjiuwen.common.data.service.*;
import com.openjiuwen.common.enums.*;
import com.openjiuwen.common.error.*;
import com.openjiuwen.common.search.AssetPackageSummaryReader;
import com.openjiuwen.common.storage.*;
import lombok.RequiredArgsConstructor;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Service;
import java.io.IOException;
import java.util.*;
import java.util.function.Function;
import java.util.stream.Collectors;

/** 只读索引源：复用共享表服务及有效版本查询，从私有对象包读取摘要，不查询文件源码或身份字段。 */
@Service
@RequiredArgsConstructor
@ConditionalOnProperty(name = {"skillhub.search.enabled", "skillhub.storage.enabled"}, havingValue = "true")
public class AssetIndexSource {
    private final MarketAssetsService assets;
    private final MarketAssetVersionsService versions;
    private final MarketCategoriesService categories;
    private final AssetPackageSummaryReader summaries;
    private final StorageService storage;
    private final SearchProperties properties;

    /** 返回严格递增的100条ID游标批次。 */
    public List<String> nextIds(String afterId) { return assets.findIndexAssetIds(afterId); }

    /** 全类型、两种可见性均可索引；只选published且具有APPROVED/success有效版本的资产。 */
    public Map<String, MarketAssetVersions> effective(List<MarketAssets> rows) {
        var scopes = rows.stream().filter(a -> Lifecycle.PUBLISHED.getCode().equals(a.getLifecycle()))
                .map(a -> new AssetVersionScope(a.getAssetId(), true, Set.of())).toList();
        if (scopes.isEmpty()) return Map.of();
        return versions.findLatestAvailable(scopes).stream().collect(Collectors.toMap(MarketAssetVersions::getAssetId, Function.identity()));
    }

    /** 判断孤儿和失效项；查询失败向上传播，不能误当作空数据库而清空索引。 */
    public Set<String> eligibleIds(List<String> ids) {
        return effective(new ArrayList<>(assets.listByIds(ids))).keySet();
    }

    /** 资产标量来自当前MySQL，包只贡献可选summary，不把清单中的其他字段送入模型。 */
    public List<SearchDocument> load(List<String> ids, Runnable heartbeat) {
        var rows = new ArrayList<>(assets.listByIds(ids)); var effective = effective(rows);
        var categoryIds = rows.stream().map(MarketAssets::getCategoryId).filter(Objects::nonNull).distinct().toList();
        Map<String, String> names = new HashMap<>();
        if (!categoryIds.isEmpty()) categories.listByIds(categoryIds).forEach(c -> names.put(c.getCategoryId(), c.getName()));
        List<SearchDocument> result = new ArrayList<>();
        for (var asset : rows) {
            heartbeat.run();
            var version = effective.get(asset.getAssetId()); if (version == null) continue;
            if (!StringCodeEnums.isValidCode(AssetType.class, asset.getAssetType()) || !StringCodeEnums.isValidCode(Visibility.class, asset.getVisibility())) {
                throw new BizException(CommonErrorCode.BUSINESS_ERROR, "索引源资产类型或可见性不合法");
            }
            String key = version.getFilePath();
            if (!StorageKeyBuilder.matchesPackage(asset.getAssetId(), version.getVersion(), key)
                    || version.getFileSize() == null || version.getFileSize() < 1
                    || version.getArtifactSha256() == null || !version.getArtifactSha256().matches("[a-fA-F0-9]{64}")) {
                throw new BizException(CommonErrorCode.BUSINESS_ERROR, "索引源包路径、大小或摘要不完整");
            }
            String summary;
            try (var input = storage.open(key, null)) {
                summary = summaries.read(input, asset.getName(), version.getFileSize(), version.getArtifactSha256());
            } catch (IOException ex) { throw new BizException(CommonErrorCode.SERVICE_UNAVAILABLE, "索引源包读取失败"); }
            heartbeat.run();
            String text = text(asset, names.get(asset.getCategoryId()), summary);
            if (text.isBlank() || text.length() > properties.getMaxInputChars()) {
                throw new BizException(CommonErrorCode.BUSINESS_ERROR, "资产检索文本为空或超过模型输入上限");
            }
            result.add(new SearchDocument(asset.getAssetId(), AssetType.fromCode(asset.getAssetType()), Visibility.fromCode(asset.getVisibility()),
                    Objects.toString(asset.getCategoryId(), ""), Objects.toString(asset.getTags(), ""), version.getVersionId(),
                    SearchDocument.sha256(text), properties.getEmbeddingModel(), text, System.currentTimeMillis()));
        }
        return List.copyOf(result);
    }

    /** 固定白名单和字段顺序，统一空白；正文与text_hash使用同一份最终输入，不静默截断。 */
    static String text(MarketAssets asset, String categoryName, String summary) {
        return String.join(" ", Objects.toString(asset.getDisplayName(), ""), Objects.toString(asset.getName(), ""),
                Objects.toString(asset.getDescription(), ""), Objects.toString(asset.getTags(), ""),
                Objects.toString(categoryName, ""), Objects.toString(summary, "")).replaceAll("\\s+", " ").strip();
    }
}
