package com.openjiuwen.iam.access;

import com.openjiuwen.iam.entity.MarketGroupMembers;
import com.openjiuwen.iam.entity.MarketGroupSkillGrants;
import com.openjiuwen.iam.entity.MarketGroups;
import com.openjiuwen.iam.service.MarketGroupMembersService;
import com.openjiuwen.iam.service.MarketGroupSkillGrantsService;
import com.openjiuwen.iam.service.MarketGroupsService;

import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import com.openjiuwen.common.constant.PaginationConstants;
import com.openjiuwen.common.enums.*;
import com.openjiuwen.common.error.BizException;
import com.openjiuwen.common.error.CommonErrorCode;
import com.openjiuwen.common.error.ErrorCode;
import com.openjiuwen.common.security.*;
import com.openjiuwen.common.data.entity.*;
import com.openjiuwen.common.data.query.AssetVersionScope;
import com.openjiuwen.common.data.service.*;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;

import java.util.*;

/** 资产读取权限及有效版本的唯一业务实现，每次回表，不跨请求缓存权限，不访问对象存储。 */
@Service
@RequiredArgsConstructor
public class AssetAccessService implements AssetAccessEvaluator {
    /** 资产和版本的权威数据。 */
    private final MarketAssetsService assets;
    private final MarketAssetVersionsService versions;
    /** 有效群组关系及授权，不以审批单替代授权行。 */
    private final MarketGroupMembersService members;
    private final MarketGroupsService groups;
    private final MarketGroupSkillGrantsService grants;
    /** 角色以数据库当前值为准，不接受调用方传入管理员标记。 */
    private final UsersService users;

    /** 单条和批量共用范围及动作规则，指定版本失败不自动回退。 */
    @Override
    public AssetAccessDecision decide(ArtifactPrincipal principal, AssetAccessAction action, String assetId, String versionId) {
        validateInputs(principal, action, Collections.singletonList(assetId));
        if (versionId != null) validateId(versionId);
        if (action == AssetAccessAction.PLAYGROUND) throw new BizException(CommonErrorCode.FORBIDDEN);
        var resources = resources(principal, action, List.of(assetId));
        ResourceScope scope = resources.get(assetId);
        if (scope == null) throw new BizException(CommonErrorCode.NOT_FOUND);
        ErrorCode failure = lifecycleFailure(scope, action);
        if (failure != null) throw new BizException(failure);
        MarketAssetVersions target = null;
        if (versionId != null) {
            target = versions.getById(versionId);
            // 先验证归属与授权，再报告下架，防止泄露其他资产的版本状态。
            if (target == null || !versionId.equals(target.getVersionId()) || !contains(scope, target)) {
                throw new BizException(CommonErrorCode.NOT_FOUND);
            }
            if (!scope.manager() || action == AssetAccessAction.DOWNLOAD) {
                if (PublishResult.OFFLINE.getCode().equals(target.getPublishResult())) {
                    throw new BizException(CommonErrorCode.ASSET_OFFLINE);
                }
                if (!available(target)) throw new BizException(CommonErrorCode.NOT_FOUND);
            }
        }
        var effective = effectiveVersions(resources).get(assetId);
        if (versionId == null) {
            target = effective;
            if (target == null && scope.manager() && action != AssetAccessAction.DOWNLOAD) {
                target = latestManagementVersions(List.of(assetId)).get(assetId);
            }
        }
        var decision = decision(scope, target, effective);
        if (decision == null || !decision.allowedActions().contains(action)) throw new BizException(CommonErrorCode.NOT_FOUND);
        return decision;
    }

    /** 按候选顺序批量过滤，查询次数不随资产数量逐条增长；无权限项不返回拒绝原因。 */
    @Override
    public Map<String, AssetAccessDecision> decideBatch(ArtifactPrincipal principal, AssetAccessAction action, List<String> assetIds) {
        validateInputs(principal, action, assetIds);
        if (assetIds.isEmpty() || action == AssetAccessAction.PLAYGROUND) return Map.of();
        var resources = resources(principal, action, assetIds.stream().distinct().toList());
        resources.values().removeIf(scope -> lifecycleFailure(scope, action) != null);
        var effective = effectiveVersions(resources);
        var managementIds = resources.values().stream().filter(scope -> scope.manager()
                        && action != AssetAccessAction.DOWNLOAD && !effective.containsKey(scope.asset().getAssetId()))
                .map(scope -> scope.asset().getAssetId()).toList();
        var management = latestManagementVersions(managementIds);
        Map<String, AssetAccessDecision> result = new LinkedHashMap<>();
        for (String assetId : assetIds) {
            ResourceScope scope = resources.get(assetId);
            if (scope == null) continue;
            var target = effective.getOrDefault(assetId, management.get(assetId));
            var decision = decision(scope, target, effective.get(assetId));
            if (decision != null && decision.allowedActions().contains(action)) result.putIfAbsent(assetId, decision);
        }
        return Collections.unmodifiableMap(result);
    }

    /** 读取当前角色和资产，先按关系限定范围，再处理生命周期和版本。 */
    private Map<String, ResourceScope> resources(ArtifactPrincipal principal, AssetAccessAction action, List<String> assetIds) {
        boolean administrator = administrator(principal);
        Map<String, ResourceScope> result = new LinkedHashMap<>();
        List<MarketAssets> restricted = new ArrayList<>();
        for (var asset : assets.listByIds(assetIds)) {
            if (!assetIds.contains(asset.getAssetId()) || !knownAssetState(asset)) continue;
            boolean owner = principal.userId() != null && principal.userId().equals(asset.getPublisherId());
            boolean manager = principal.groupId() == null && (administrator || owner);
            boolean publicOrOwner = principal.groupId() == null && (owner || Visibility.PUBLIC.getCode().equals(asset.getVisibility()));
            var all = new AssetVersionScope(asset.getAssetId(), true, Set.of());
            if (publicOrOwner) {
                result.put(asset.getAssetId(), new ResourceScope(asset, all, all, manager));
            } else {
                // 管理员的查看权限不自动扩大原有下载范围，下载仍取公开/作者/群组授权。
                if (manager && action != AssetAccessAction.DOWNLOAD) {
                    result.put(asset.getAssetId(), new ResourceScope(asset, all,
                            new AssetVersionScope(asset.getAssetId(), false, Set.of()), true));
                }
                restricted.add(asset);
            }
        }
        if (restricted.isEmpty()) return result;
        Set<String> groupIds = groupIds(principal);
        if (groupIds.isEmpty()) return result;
        var rows = grants.list(Wrappers.<MarketGroupSkillGrants>lambdaQuery().in(MarketGroupSkillGrants::getGroupId, groupIds)
                .in(MarketGroupSkillGrants::getAssetId, restricted.stream().map(MarketAssets::getAssetId).toList()));
        for (var asset : restricted) {
            var scoped = rows.stream().filter(g -> asset.getAssetId().equals(g.getAssetId()) && groupIds.contains(g.getGroupId())).toList();
            if (scoped.isEmpty()) continue;
            boolean all = scoped.stream().anyMatch(g -> g.getVersionId() == null);
            Set<String> ids = new HashSet<>();
            scoped.stream().map(MarketGroupSkillGrants::getVersionId).filter(Objects::nonNull).forEach(ids::add);
            var granted = new AssetVersionScope(asset.getAssetId(), all, ids);
            ResourceScope management = result.get(asset.getAssetId());
            boolean manager = management != null && management.manager();
            var reading = manager ? management.versions() : granted;
            result.put(asset.getAssetId(), new ResourceScope(asset, reading, granted, manager));
        }
        return result;
    }

    /** 用户角色从数据库回读；群组密钥不会继承创建者的作者或管理员身份。 */
    private boolean administrator(ArtifactPrincipal principal) {
        if (principal.groupId() != null) {
            if (principal.userId() != null) throw new BizException(CommonErrorCode.UNAUTHORIZED);
            return false;
        }
        if (principal.userId() == null) {
            if (principal.consumerType() != ConsumerType.ANONYMOUS) throw new BizException(CommonErrorCode.UNAUTHORIZED);
            return false;
        }
        if (principal.consumerType() != ConsumerType.USER) throw new BizException(CommonErrorCode.UNAUTHORIZED);
        var user = users.getById(principal.userId());
        if (user == null || !UserStatus.ACTIVE.getCode().equals(user.getStatus())) throw new BizException(CommonErrorCode.UNAUTHORIZED);
        if (!StringCodeEnums.isValidCode(UserRole.class, user.getRoleCode())) throw new BizException(CommonErrorCode.UNAUTHORIZED);
        return UserRole.SYSTEM_ADMIN.getCode().equals(user.getRoleCode());
    }

    /** 群组密钥只检查当前组；用户按成员关系和群主关系获取仍存在的群组。 */
    private Set<String> groupIds(ArtifactPrincipal principal) {
        if (principal.groupId() != null) return groups.getById(principal.groupId()) == null ? Set.of() : Set.of(principal.groupId());
        if (principal.userId() == null) return Set.of();
        Set<String> ids = new HashSet<>();
        members.list(Wrappers.<MarketGroupMembers>lambdaQuery().eq(MarketGroupMembers::getUserId, principal.userId()))
                .forEach(member -> ids.add(member.getGroupId()));
        groups.list(Wrappers.<MarketGroups>lambdaQuery().eq(MarketGroups::getOwnerId, principal.userId()))
                .forEach(group -> ids.add(group.getGroupId()));
        if (ids.isEmpty()) return Set.of();
        Set<String> existing = new HashSet<>();
        groups.listByIds(ids).forEach(group -> existing.add(group.getGroupId()));
        ids.retainAll(existing);
        return ids;
    }

    /** 对外版本只从已发布资产中选择，SQL 在授权范围内先过滤状态再排名。 */
    private Map<String, MarketAssetVersions> effectiveVersions(Map<String, ResourceScope> resources) {
        var scopes = resources.values().stream().filter(s -> Lifecycle.PUBLISHED.getCode().equals(s.asset().getLifecycle()))
                .map(ResourceScope::versions).toList();
        Map<String, MarketAssetVersions> result = new HashMap<>();
        if (scopes.isEmpty()) return result;
        for (var version : versions.findLatestAvailable(scopes)) {
            ResourceScope scope = resources.get(version.getAssetId());
            if (scope != null && contains(scope, version) && available(version)
                    && Lifecycle.PUBLISHED.getCode().equals(scope.asset().getLifecycle())) result.put(version.getAssetId(), version);
        }
        return result;
    }

    /** 作者/管理员没有对外版本时选择管理目标，不改变对外有效版本。 */
    private Map<String, MarketAssetVersions> latestManagementVersions(List<String> assetIds) {
        Map<String, MarketAssetVersions> result = new HashMap<>();
        if (!assetIds.isEmpty()) {
            for (var version : versions.findLatestForManagement(assetIds)) {
                if (assetIds.contains(version.getAssetId())) result.put(version.getAssetId(), version);
            }
        }
        return result;
    }

    /** 管理查看可以指向非公开版本，但只有正常上架且已过审版本具有下载准入。 */
    private AssetAccessDecision decision(ResourceScope scope, MarketAssetVersions target, MarketAssetVersions effective) {
        if (target == null || !contains(scope, target)) return null;
        boolean downloadable = Lifecycle.PUBLISHED.getCode().equals(scope.asset().getLifecycle()) && available(target)
                && contains(scope.downloads(), target);
        if (!scope.manager() && !downloadable) return null;
        Set<AssetAccessAction> actions = EnumSet.of(AssetAccessAction.VIEW, AssetAccessAction.LIST_FILES, AssetAccessAction.PREVIEW);
        if (downloadable) actions.add(AssetAccessAction.DOWNLOAD);
        return new AssetAccessDecision(scope.asset().getAssetId(), target, effective, scope.versions(), actions, scope.manager());
    }

    /** 私有无权限资源已在范围查询时剔除，只有获准关系才能得到下架信息。 */
    private ErrorCode lifecycleFailure(ResourceScope scope, AssetAccessAction action) {
        String lifecycle = scope.asset().getLifecycle();
        if (Lifecycle.PUBLISHED.getCode().equals(lifecycle)) return null;
        if (scope.manager() && action != AssetAccessAction.DOWNLOAD) return null;
        return Lifecycle.OFFLINE.getCode().equals(lifecycle) || Lifecycle.DEPRECATED.getCode().equals(lifecycle)
                ? CommonErrorCode.ASSET_OFFLINE : CommonErrorCode.NOT_FOUND;
    }

    /** 版本必须同时满足资产归属和授权范围约束。 */
    private boolean contains(ResourceScope scope, MarketAssetVersions version) {
        return contains(scope.versions(), version);
    }

    /** 查看范围与下载范围分别核验，管理员管理查看不会隐式取得下载权限。 */
    private boolean contains(AssetVersionScope scope, MarketAssetVersions version) {
        return scope.assetId().equals(version.getAssetId()) && (scope.allVersions() || scope.versionIds().contains(version.getVersionId()));
    }

    /** 审核通过与发布成功同时成立才是对外可用状态。 */
    private boolean available(MarketAssetVersions version) {
        return ModerationStatus.APPROVED.getCode().equals(version.getModerationStatus())
                && PublishResult.SUCCESS.getCode().equals(version.getPublishResult());
    }

    /** 对未知持久化状态默认拒绝，避免新编码被意外放行。 */
    private boolean knownAssetState(MarketAssets asset) {
        return Arrays.stream(Visibility.values()).anyMatch(v -> v.getCode().equals(asset.getVisibility()))
                && Arrays.stream(Lifecycle.values()).anyMatch(v -> v.getCode().equals(asset.getLifecycle()));
    }

    /** 统一内部调用边界，批量候选数量与公共分页上限一致。 */
    private void validateInputs(ArtifactPrincipal principal, AssetAccessAction action, List<String> assetIds) {
        Objects.requireNonNull(principal, "principal");
        Objects.requireNonNull(action, "action");
        Objects.requireNonNull(assetIds, "assetIds");
        if (assetIds.size() > PaginationConstants.MAX_PAGE_SIZE) throw new BizException(CommonErrorCode.PARAM_INVALID, "资产批量解析超过公共分页上限");
        assetIds.forEach(this::validateId);
    }

    /** 与资产接口及表字段统一的 ID 长度约束。 */
    private void validateId(String id) {
        if (id == null || id.isBlank() || id.length() > 50) throw new BizException(CommonErrorCode.PARAM_INVALID);
    }

    /** 单资产可信范围，manager 只来自作者关系或数据库管理员角色。 */
    private record ResourceScope(MarketAssets asset, AssetVersionScope versions, AssetVersionScope downloads, boolean manager) { }
}
