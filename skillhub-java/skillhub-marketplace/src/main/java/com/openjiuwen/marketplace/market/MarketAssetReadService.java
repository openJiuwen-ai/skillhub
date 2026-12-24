package com.openjiuwen.marketplace.market;

import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import com.openjiuwen.common.data.entity.*;
import com.openjiuwen.common.data.service.*;
import com.openjiuwen.common.enums.*;
import com.openjiuwen.common.security.*;
import com.openjiuwen.common.error.BizException;
import com.openjiuwen.common.error.CommonErrorCode;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import java.util.*;
import java.util.function.Function;
import java.util.stream.Collectors;

/** 列表只读数据库阶段，草稿限定本人，废弃资产限作者/系统管理员；不在事务内调用外部检索。 */
@Service
@RequiredArgsConstructor
public class MarketAssetReadService {
    /** 资产归属表级查询，禁止跨模块依赖实现类。 */
    private final MarketAssetsService assets;
    /** 分类展示名批量读取。 */
    private final MarketCategoriesService categories;
    /** 发布者展示名批量读取。 */
    private final UsersService users;
    /** 公共可见性及唯一有效版本解析入口。 */
    private final AssetAccessEvaluator access;
    /** 草稿版本使用共享版本契约按页批量读取，不误用对外有效版本或逐条查询。 */
    private final MarketAssetVersionsService versions;

    /** 废弃资产按数据库当前角色限定本人或全局范围，不借用公开有效版本，缺少版本仍可展示删除。 */
    @Transactional(readOnly = true)
    public MarketAssetPage deprecated(ArtifactPrincipal principal, MarketAssetQuery query) {
        if (principal == null || principal.userId() == null || principal.groupId() != null
                || principal.consumerType() != ConsumerType.USER) {
            throw new BizException(CommonErrorCode.UNAUTHORIZED);
        }
        Objects.requireNonNull(query, "query");
        var user = users.getById(principal.userId());
        if (user == null || !principal.userId().equals(user.getUserId()) || !UserStatus.ACTIVE.getCode().equals(user.getStatus())
                || !StringCodeEnums.isValidCode(UserRole.class, user.getRoleCode())) {
            throw new BizException(CommonErrorCode.UNAUTHORIZED);
        }
        boolean administrator = UserRole.SYSTEM_ADMIN.getCode().equals(user.getRoleCode());
        long number = query.normalizedPageNum(), size = query.normalizedPageSize();
        var page = assets.findDeprecatedPage(new Page<MarketAssets>(number, size), query.criteria(true), principal.userId(), administrator);
        var rows = page.getRecords();
        if (rows.isEmpty()) return new MarketAssetPage(List.of(), page.getTotal(), number, size, false, MarketTotalScope.DATABASE);
        if (rows.stream().anyMatch(asset -> !Lifecycle.DEPRECATED.getCode().equals(asset.getLifecycle())
                || (!administrator && !principal.userId().equals(asset.getPublisherId())))) {
            throw new BizException(CommonErrorCode.FORBIDDEN);
        }
        var latest = versions.findLatestForManagement(rows.stream().map(MarketAssets::getAssetId).toList()).stream()
                .collect(Collectors.toMap(MarketAssetVersions::getAssetId, Function.identity()));
        Map<String, String> categoryNames = new HashMap<>(), publisherNames = new HashMap<>();
        var categoryIds = rows.stream().map(MarketAssets::getCategoryId).filter(Objects::nonNull).collect(Collectors.toSet());
        var publisherIds = rows.stream().map(MarketAssets::getPublisherId).filter(Objects::nonNull).collect(Collectors.toSet());
        if (!categoryIds.isEmpty()) categories.listByIds(categoryIds).forEach(value -> categoryNames.put(value.getCategoryId(), value.getName()));
        if (!publisherIds.isEmpty()) users.listByIds(publisherIds).forEach(value -> publisherNames.put(value.getUserId(), value.getName()));
        var cards = new ArrayList<MarketAssetCard>();
        for (var asset : rows) {
            var version = latest.get(asset.getAssetId());
            var tags = Arrays.stream(Objects.toString(asset.getTags(), "").split("[,，]")).map(String::strip)
                    .filter(tag -> !tag.isEmpty()).distinct().toList();
            cards.add(new MarketAssetCard(asset.getAssetId(), asset.getName(), asset.getDisplayName(), asset.getDescription(),
                    AssetType.fromCode(asset.getAssetType()), asset.getCategoryId(), categoryNames.get(asset.getCategoryId()), tags,
                    asset.getPublisherId(), publisherNames.get(asset.getPublisherId()), version == null ? null : version.getVersionId(),
                    version == null ? null : version.getVersion(), asset.getCreateTime(), asset.getUpdateTime(), Lifecycle.DEPRECATED,
                    version == null ? null : ModerationStatus.fromCode(version.getModerationStatus())));
        }
        return new MarketAssetPage(cards, page.getTotal(), number, size, false, MarketTotalScope.DATABASE);
    }

    /** 本人草稿先分页再批量装配，角色不会扩大归属范围；标签仍读取现有资产级字段。 */
    @Transactional(readOnly = true)
    public MarketAssetPage drafts(ArtifactPrincipal principal, MarketAssetQuery query) {
        if (principal == null || principal.userId() == null || principal.groupId() != null
                || principal.consumerType() != ConsumerType.USER) {
            throw new BizException(CommonErrorCode.UNAUTHORIZED);
        }
        Objects.requireNonNull(query, "query");
        long number = query.normalizedPageNum(), size = query.normalizedPageSize();
        var page = assets.findDraftPage(new Page<MarketAssets>(number, size), query.criteria(true), principal.userId());
        var rows = page.getRecords();
        if (rows.isEmpty()) return new MarketAssetPage(List.of(), page.getTotal(), number, size, false, MarketTotalScope.DATABASE);
        // SQL已限定归属，装配边界再核对一次，防止错误数据源把其他作者的草稿传给当前用户。
        if (rows.stream().anyMatch(asset -> !principal.userId().equals(asset.getPublisherId()))) {
            throw new BizException(CommonErrorCode.FORBIDDEN);
        }
        if (rows.stream().anyMatch(asset -> !Lifecycle.DRAFT.getCode().equals(asset.getLifecycle()))) {
            throw new BizException(CommonErrorCode.CONFLICT, "资产状态已变化，请重新查询");
        }
        var drafts = versions.findLatestDrafts(rows.stream().map(MarketAssets::getAssetId).toList()).stream()
                .collect(Collectors.toMap(MarketAssetVersions::getAssetId, Function.identity()));
        var categoryIds = rows.stream().map(MarketAssets::getCategoryId).filter(Objects::nonNull).collect(Collectors.toSet());
        Map<String, String> categoryNames = new HashMap<>();
        if (!categoryIds.isEmpty()) categories.listByIds(categoryIds).forEach(category -> categoryNames.put(category.getCategoryId(), category.getName()));
        var publisher = users.getById(principal.userId());
        var cards = new ArrayList<MarketAssetCard>();
        for (var asset : rows) {
            var draft = drafts.get(asset.getAssetId());
            if (draft == null || !ModerationStatus.DRAFT.getCode().equals(draft.getModerationStatus())
                    || !PublishResult.PENDING.getCode().equals(draft.getPublishResult()) || draft.getReviewRecordId() != null) {
                throw new BizException(CommonErrorCode.CONFLICT, "草稿状态已变化，请重新查询");
            }
            // 这里只返回资产级标签，不宣称每个版本具有独立标签快照。
            var tags = Arrays.stream(Objects.toString(asset.getTags(), "").split("[,，]")).map(String::strip)
                    .filter(tag -> !tag.isEmpty()).distinct().toList();
            cards.add(new MarketAssetCard(asset.getAssetId(), asset.getName(), asset.getDisplayName(), asset.getDescription(),
                    AssetType.fromCode(asset.getAssetType()), asset.getCategoryId(), categoryNames.get(asset.getCategoryId()), tags,
                    asset.getPublisherId(), publisher == null ? null : publisher.getName(), draft.getVersionId(), draft.getVersion(),
                    asset.getCreateTime(), draft.getUpdateTime(), Lifecycle.fromCode(asset.getLifecycle()),
                    ModerationStatus.fromCode(draft.getModerationStatus())));
        }
        return new MarketAssetPage(cards, page.getTotal(), number, size, false, MarketTotalScope.DATABASE);
    }

    /** SQL完整分页用于普通市场及LIKE降级，WHERE先于COUNT和LIMIT，避免多版本导致重复资产。 */
    @Transactional(readOnly = true)
    public MarketAssetPage database(MarketAssetQuery query, boolean degraded) {
        long number = query.normalizedPageNum(), size = query.normalizedPageSize();
        var page = assets.findMarketPage(new Page<MarketAssets>(number, size), query.criteria(true));
        return new MarketAssetPage(cards(page.getRecords()), page.getTotal(), number, size, degraded, MarketTotalScope.DATABASE);
    }

    /** SQL先筛选全部有限候选，再批量解析有效版本，最后按融合ID顺序切页；不会把LIKE当成语义筛选。 */
    @Transactional(readOnly = true)
    public MarketAssetPage candidates(MarketAssetQuery query, List<String> rankedIds, boolean degraded) {
        long number = query.normalizedPageNum(), size = query.normalizedPageSize();
        if (rankedIds.isEmpty()) return new MarketAssetPage(List.of(), 0, number, size, degraded, MarketTotalScope.CANDIDATES);
        // 先筛选完整候选窗口，再切页，保证标签及权限过滤不会制造错误的total或空洞页。
        var rows = assets.findMarketCandidates(query.criteria(false), rankedIds);
        Map<String, MarketAssetCard> found = cards(rows).stream().collect(Collectors.toMap(MarketAssetCard::assetId, Function.identity()));
        var ordered = rankedIds.stream().distinct().map(found::get).filter(Objects::nonNull).toList();
        long offset = Math.multiplyExact(number - 1, size);
        var records = offset >= ordered.size() ? List.<MarketAssetCard>of()
                : ordered.subList((int) offset, (int) Math.min(ordered.size(), offset + size));
        return new MarketAssetPage(records, ordered.size(), number, size, degraded, MarketTotalScope.CANDIDATES);
    }

    /** 批量读取分类和发布者，仅选择已获准公开有效版本；公开范围不因传入令牌角色而扩大。 */
    private List<MarketAssetCard> cards(List<MarketAssets> rows) {
        if (rows.isEmpty()) return List.of();
        var ids = rows.stream().map(MarketAssets::getAssetId).toList();
        // 正常列表允许匿名，此处固定公开资源范围，避免作者/管理员带入管理可见性。
        var decisions = access.decideBatch(ArtifactPrincipal.anonymous(), AssetAccessAction.VIEW, ids);
        Set<String> categoryIds = rows.stream().map(MarketAssets::getCategoryId).filter(Objects::nonNull).collect(Collectors.toSet());
        Set<String> publisherIds = rows.stream().map(MarketAssets::getPublisherId).filter(Objects::nonNull).collect(Collectors.toSet());
        Map<String, String> categoryNames = new HashMap<>(), publisherNames = new HashMap<>();
        if (!categoryIds.isEmpty()) categories.listByIds(categoryIds).forEach(c -> categoryNames.put(c.getCategoryId(), c.getName()));
        if (!publisherIds.isEmpty()) users.listByIds(publisherIds).forEach(u -> publisherNames.put(u.getUserId(), u.getName()));
        var result = new ArrayList<MarketAssetCard>();
        for (var asset : rows) {
            var decision = decisions.get(asset.getAssetId());
            if (decision == null || decision.effectiveVersion() == null
                    || !Visibility.PUBLIC.getCode().equals(asset.getVisibility()) || !Lifecycle.PUBLISHED.getCode().equals(asset.getLifecycle())
                    || !StringCodeEnums.isValidCode(AssetType.class, asset.getAssetType())) continue;
            var version = decision.effectiveVersion();
            if (!asset.getAssetId().equals(version.getAssetId()) || !ModerationStatus.APPROVED.getCode().equals(version.getModerationStatus())
                    || !PublishResult.SUCCESS.getCode().equals(version.getPublishResult())) continue;
            var tags = Arrays.stream(Objects.toString(asset.getTags(), "").split("[,，]")).map(String::strip).filter(t -> !t.isEmpty()).distinct().toList();
            result.add(new MarketAssetCard(asset.getAssetId(), asset.getName(), asset.getDisplayName(), asset.getDescription(),
                    AssetType.fromCode(asset.getAssetType()), asset.getCategoryId(), categoryNames.get(asset.getCategoryId()), tags,
                    asset.getPublisherId(), publisherNames.get(asset.getPublisherId()), version.getVersionId(), version.getVersion(),
                    asset.getCreateTime(), asset.getUpdateTime(), Lifecycle.fromCode(asset.getLifecycle()),
                    ModerationStatus.fromCode(version.getModerationStatus())));
        }
        return List.copyOf(result);
    }
}
