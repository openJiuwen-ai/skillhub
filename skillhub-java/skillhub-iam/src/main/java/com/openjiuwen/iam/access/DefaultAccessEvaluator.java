package com.openjiuwen.iam.access;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.openjiuwen.iam.entity.MarketGroupMembers;
import com.openjiuwen.iam.entity.MarketGroupSkillGrants;
import com.openjiuwen.iam.entity.MarketGroups;
import com.openjiuwen.iam.service.MarketGroupMembersService;
import com.openjiuwen.iam.service.MarketGroupSkillGrantsService;
import com.openjiuwen.iam.service.MarketGroupsService;
import com.openjiuwen.common.data.entity.MarketAssets;
import com.openjiuwen.common.data.entity.MarketAssetVersions;
import com.openjiuwen.common.data.service.MarketAssetsService;
import com.openjiuwen.common.data.service.MarketAssetVersionsService;
import com.openjiuwen.common.enums.Lifecycle;
import com.openjiuwen.common.enums.ModerationStatus;
import com.openjiuwen.common.enums.PublishResult;
import com.openjiuwen.common.enums.RolePermissions;
import com.openjiuwen.common.enums.Visibility;
import com.openjiuwen.common.error.CommonErrorCode;
import com.openjiuwen.common.security.AccessAction;
import com.openjiuwen.common.security.AccessDecision;
import com.openjiuwen.common.security.AccessEvaluator;
import com.openjiuwen.common.security.AccessPrincipal;
import com.openjiuwen.common.security.AccessResource;
import org.springframework.stereotype.Service;
import org.springframework.util.StringUtils;

import java.util.Collection;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.stream.Collectors;

/**
 * 资源级访问判定引擎实现。
 *
 * <p>集中实现资产/版本与群组的访问判定顺序和 401/403/404/410/422 返回约定：
 * <ol>
 *     <li>请求参数与动作/资源组合校验：参数缺失或组合非法返回 400；</li>
 *     <li>主体/凭据有效性：匿名执行 MANAGE/REVIEW/GRANT 返回 401，群组密钥执行管理/审核/授权返回 403，
 *         PLAYGROUND 本期恒返回 403；</li>
 *     <li>资源存在性：资产/版本/群组不存在返回 404，不泄露资源是否存在；</li>
 *     <li>MANAGE：资产作者 / 系统管理员 / 群主，不满足 403；</li>
 *     <li>生命周期 offline/deprecated：410，作者/管理员可 VIEW，不可 DOWNLOAD；</li>
 *     <li>版本：非作者/管理员仅能访问 APPROVED 且未下架版本，无可用版本返回 404；</li>
 *     <li>关系：公开 → 群组成员授权 → 群组密钥授权；</li>
 *     <li>默认拒绝私有资产 404，避免泄露资源是否存在。</li>
 * </ol>
 */
@Service
public class DefaultAccessEvaluator implements AccessEvaluator {

    private final MarketAssetsService marketAssetsService;

    private final MarketAssetVersionsService marketAssetVersionsService;

    private final MarketGroupsService marketGroupsService;

    private final MarketGroupMembersService marketGroupMembersService;

    private final MarketGroupSkillGrantsService marketGroupSkillGrantsService;

    /**
     * 构造访问判定引擎。
     *
     * @param marketAssetsService           共享资产表级服务
     * @param marketAssetVersionsService    共享版本表级服务
     * @param marketGroupsService           群组表级服务
     * @param marketGroupMembersService     群组成员表级服务
     * @param marketGroupSkillGrantsService 群组授权表级服务
     */
    public DefaultAccessEvaluator(MarketAssetsService marketAssetsService,
                                  MarketAssetVersionsService marketAssetVersionsService,
                                  MarketGroupsService marketGroupsService,
                                  MarketGroupMembersService marketGroupMembersService,
                                  MarketGroupSkillGrantsService marketGroupSkillGrantsService) {
        this.marketAssetsService = marketAssetsService;
        this.marketAssetVersionsService = marketAssetVersionsService;
        this.marketGroupsService = marketGroupsService;
        this.marketGroupMembersService = marketGroupMembersService;
        this.marketGroupSkillGrantsService = marketGroupSkillGrantsService;
    }

    /**
     * 判定主体对资源执行动作是否允许。
     *
     * @param principal 访问主体
     * @param action    访问动作
     * @param resource  资源引用
     * @return 判定结果
     */
    @Override
    public AccessDecision decide(AccessPrincipal principal, AccessAction action, AccessResource resource) {
        AccessPrincipal effective = principal == null ? AccessPrincipal.anonymous() : principal;
        if (action == null || resource == null || resource.getType() == null) {
            return AccessDecision.deny(CommonErrorCode.PARAM_INVALID, "访问判定参数不完整");
        }
        // 先校验参数与动作/资源组合，再校验主体凭据，最后才读取资源，避免泄露资源是否存在
        AccessDecision requestDecision = validateRequest(action, resource);
        if (requestDecision != null) {
            return requestDecision;
        }
        AccessDecision credentialDecision = validateCredential(effective, action);
        if (credentialDecision != null) {
            return credentialDecision;
        }
        return switch (resource.getType()) {
            case ASSET -> decideAsset(effective, action, resource);
            case GROUP -> decideGroup(effective, action, resource);
        };
    }

    /**
     * 校验判定参数以及动作与资源类型是否匹配。
     *
     * @param action   访问动作
     * @param resource 资源引用
     * @return 校验失败返回拒绝结果；通过返回 null
     */
    private AccessDecision validateRequest(AccessAction action, AccessResource resource) {
        return switch (resource.getType()) {
            case ASSET -> {
                if (!StringUtils.hasText(resource.getAssetId())) {
                    yield AccessDecision.deny(CommonErrorCode.PARAM_INVALID, "资产 ID 不能为空");
                }
                if (action == AccessAction.GRANT) {
                    yield AccessDecision.deny(CommonErrorCode.PARAM_INVALID, "群组授权请使用 GROUP 资源");
                }
                yield null;
            }
            case GROUP -> {
                if (!StringUtils.hasText(resource.getGroupId())) {
                    yield AccessDecision.deny(CommonErrorCode.PARAM_INVALID, "群组 ID 不能为空");
                }
                if (action != AccessAction.VIEW && action != AccessAction.MANAGE
                        && action != AccessAction.GRANT && action != AccessAction.PLAYGROUND) {
                    yield AccessDecision.deny(CommonErrorCode.PARAM_INVALID, "群组资源不支持该动作");
                }
                if (action == AccessAction.GRANT && !StringUtils.hasText(resource.getAssetId())) {
                    yield AccessDecision.deny(CommonErrorCode.PARAM_INVALID, "群组授权缺少资产 ID");
                }
                yield null;
            }
        };
    }

    /**
     * 校验主体/凭据是否具备执行动作的基本资格，必须先于资源存在性判定。
     *
     * @param principal 访问主体
     * @param action    访问动作
     * @return 校验失败返回拒绝结果；通过返回 null
     */
    private AccessDecision validateCredential(AccessPrincipal principal, AccessAction action) {
        if (action == AccessAction.PLAYGROUND) {
            return AccessDecision.deny(CommonErrorCode.FORBIDDEN, "在线体验本期未开放");
        }
        if (action == AccessAction.MANAGE || action == AccessAction.REVIEW) {
            if (principal.isGroupKey()) {
                return AccessDecision.deny(CommonErrorCode.FORBIDDEN, "访问密钥仅可用于资源读取");
            }
            if (!principal.isUser()) {
                return AccessDecision.deny(CommonErrorCode.UNAUTHORIZED);
            }
        }
        if (action == AccessAction.GRANT) {
            if (principal.isGroupKey()) {
                return AccessDecision.deny(CommonErrorCode.FORBIDDEN, "访问密钥不可执行授权操作");
            }
            if (!principal.isUser()) {
                return AccessDecision.deny(CommonErrorCode.UNAUTHORIZED);
            }
        }
        return null;
    }

    /**
     * 资产/版本资源判定。
     *
     * @param principal 访问主体
     * @param action    访问动作
     * @param resource  资源引用
     * @return 判定结果
     */
    private AccessDecision decideAsset(AccessPrincipal principal, AccessAction action, AccessResource resource) {
        if (!StringUtils.hasText(resource.getAssetId())) {
            return AccessDecision.deny(CommonErrorCode.PARAM_INVALID, "资产 ID 不能为空");
        }
        MarketAssets asset = marketAssetsService.getById(resource.getAssetId());
        if (asset == null) {
            return AccessDecision.deny(CommonErrorCode.NOT_FOUND, "资产不存在");
        }
        MarketAssetVersions version = null;
        if (StringUtils.hasText(resource.getVersionId())) {
            version = marketAssetVersionsService.getById(resource.getVersionId());
            if (version == null || !resource.getAssetId().equals(version.getAssetId())) {
                return AccessDecision.deny(CommonErrorCode.NOT_FOUND, "版本不存在");
            }
        }

        boolean owner = isOwner(principal, asset);
        boolean admin = principal.isSystemAdmin();
        boolean groupKey = principal.isGroupKey();

        if (action == AccessAction.MANAGE) {
            if (!principal.hasPermission(RolePermissions.ASSET_MANAGE_OWN)) {
                return AccessDecision.deny(CommonErrorCode.FORBIDDEN);
            }
            if (owner || admin) {
                return AccessDecision.allow();
            }
            return AccessDecision.deny(CommonErrorCode.FORBIDDEN);
        }
        if (action == AccessAction.REVIEW) {
            AccessDecision reviewDecision = decideReview(principal, groupKey);
            if (reviewDecision != null) {
                return reviewDecision;
            }
            // 审核员可审核非自有资产；生命周期下架/废弃不可审核
            if (isOfflineOrDeprecated(asset.getLifecycle())) {
                return AccessDecision.deny(CommonErrorCode.ASSET_OFFLINE, "资产已下架");
            }
            return AccessDecision.allow();
        }

        if (isOfflineOrDeprecated(asset.getLifecycle())) {
            if (action == AccessAction.DOWNLOAD) {
                return AccessDecision.deny(CommonErrorCode.ASSET_OFFLINE, "资产已下架");
            }
            // 作者/管理员可查看、列文件、预览；其他主体返回 410
            if (owner || admin) {
                return AccessDecision.allow();
            }
            return AccessDecision.deny(CommonErrorCode.ASSET_OFFLINE, "资产已下架");
        }
        // 草稿或未知生命周期仅作者/管理员可访问，其他主体不泄露资源存在
        if (!Lifecycle.PUBLISHED.getCode().equals(asset.getLifecycle())
                && !(owner || admin)) {
            return AccessDecision.deny(CommonErrorCode.NOT_FOUND, "资产不存在");
        }

        if (version != null) {
            AccessDecision versionDecision = decideVersionAccess(action, version, owner, admin);
            if (versionDecision != null) {
                return versionDecision;
            }
        } else {
            boolean approvedAvailable = hasApprovedAvailableVersion(asset.getAssetId());
            if (!approvedAvailable && !(owner || admin)) {
                return AccessDecision.deny(CommonErrorCode.NOT_FOUND, "资产不存在");
            }
        }

        // 关系：作者/管理员 → 公开 → 群组成员授权 → 群组密钥授权
        if (owner || admin) {
            return AccessDecision.allow();
        }
        String visibility = asset.getVisibility();
        boolean publicAsset = !StringUtils.hasText(visibility)
                || Visibility.PUBLIC.getCode().equals(visibility);
        if (publicAsset) {
            return AccessDecision.allow();
        }
        if (principal.isUser() && hasUsableGroupGrantForUser(principal.getUserId(), asset.getAssetId(), version)) {
            return AccessDecision.allow();
        }
        if (groupKey && hasUsableGroupGrantForGroup(principal.getGroupKeyGroupId(), asset.getAssetId(), version)) {
            return AccessDecision.allow();
        }
        return AccessDecision.deny(CommonErrorCode.NOT_FOUND, "资产不存在或无权访问");
    }

    /**
     * 审核动作判定；返回 null 表示前置条件通过，继续生命周期判断。
     *
     * @param principal 访问主体
     * @param groupKey  是否群组密钥主体
     * @return 判定结果或 null
     */
    private AccessDecision decideReview(AccessPrincipal principal, boolean groupKey) {
        if (groupKey) {
            return AccessDecision.deny(CommonErrorCode.FORBIDDEN, "访问密钥不可执行审核操作");
        }
        if (!principal.isUser()) {
            return AccessDecision.deny(CommonErrorCode.UNAUTHORIZED);
        }
        if (!principal.hasPermission(RolePermissions.MODERATION_REVIEW)) {
            return AccessDecision.deny(CommonErrorCode.FORBIDDEN);
        }
        return null;
    }

    /**
     * 指定版本的访问判定；返回 null 表示继续走关系判定。
     *
     * @param action  动作
     * @param version 版本
     * @param owner   是否资产作者
     * @param admin   是否系统管理员
     * @return 判定结果或 null
     */
    private AccessDecision decideVersionAccess(AccessAction action, MarketAssetVersions version,
                                               boolean owner, boolean admin) {
        boolean ownerOrAdmin = owner || admin;
        boolean rejected = ModerationStatus.REJECTED.getCode().equals(version.getModerationStatus());
        boolean approved = ModerationStatus.APPROVED.getCode().equals(version.getModerationStatus());
        boolean offline = PublishResult.OFFLINE.getCode().equals(version.getPublishResult());

        if (action == AccessAction.DOWNLOAD) {
            if (offline) {
                return AccessDecision.deny(CommonErrorCode.ASSET_OFFLINE, "版本已下架");
            }
            if (rejected) {
                return ownerOrAdmin
                        ? AccessDecision.deny(CommonErrorCode.FORBIDDEN, "驳回版本不可下载")
                        : AccessDecision.deny(CommonErrorCode.NOT_FOUND, "版本不存在");
            }
            if (!approved) {
                return ownerOrAdmin ? null : AccessDecision.deny(CommonErrorCode.NOT_FOUND, "版本不存在");
            }
            return null;
        }

        // 查看类动作：作者/管理员可查看全部自有/管理版本，其他主体仅可查看已过审且未下架版本
        if (offline) {
            return ownerOrAdmin
                    ? AccessDecision.allow()
                    : AccessDecision.deny(CommonErrorCode.ASSET_OFFLINE, "版本已下架");
        }
        if (rejected || !approved) {
            return ownerOrAdmin
                    ? AccessDecision.allow()
                    : AccessDecision.deny(CommonErrorCode.NOT_FOUND, "版本不存在");
        }
        return null;
    }

    /**
     * 群组资源判定。
     *
     * @param principal 访问主体
     * @param action    动作
     * @param resource  资源引用
     * @return 判定结果
     */
    private AccessDecision decideGroup(AccessPrincipal principal, AccessAction action, AccessResource resource) {
        if (!StringUtils.hasText(resource.getGroupId())) {
            return AccessDecision.deny(CommonErrorCode.PARAM_INVALID, "群组 ID 不能为空");
        }
        MarketGroups group = marketGroupsService.getById(resource.getGroupId());
        if (group == null) {
            return AccessDecision.deny(CommonErrorCode.NOT_FOUND, "群组不存在");
        }
        boolean owner = principal.isUser() && group.getOwnerId() != null
                && group.getOwnerId().equals(principal.getUserId());
        boolean admin = principal.isSystemAdmin();
        boolean groupKey = principal.isGroupKey();

        if (action == AccessAction.VIEW) {
            if (groupKey || !principal.isUser()) {
                return AccessDecision.deny(CommonErrorCode.NOT_FOUND, "群组不存在或无权访问");
            }
            if (owner || admin || isGroupMember(principal.getUserId(), group.getGroupId())) {
                return AccessDecision.allow();
            }
            return AccessDecision.deny(CommonErrorCode.NOT_FOUND, "群组不存在或无权访问");
        }
        if (action == AccessAction.MANAGE) {
            if (!principal.hasPermission(RolePermissions.GROUP_MANAGE)) {
                return AccessDecision.deny(CommonErrorCode.FORBIDDEN);
            }
            if (owner || admin) {
                return AccessDecision.allow();
            }
            return isGroupMember(principal.getUserId(), group.getGroupId())
                    ? AccessDecision.deny(CommonErrorCode.FORBIDDEN)
                    : AccessDecision.deny(CommonErrorCode.NOT_FOUND, "群组不存在或无权访问");
        }
        if (action == AccessAction.GRANT) {
            if (!principal.hasPermission(RolePermissions.GROUP_MANAGE)) {
                return AccessDecision.deny(CommonErrorCode.FORBIDDEN);
            }
            if (!(owner || admin)) {
                return isGroupMember(principal.getUserId(), group.getGroupId())
                        ? AccessDecision.deny(CommonErrorCode.FORBIDDEN)
                        : AccessDecision.deny(CommonErrorCode.NOT_FOUND, "群组不存在或无权访问");
            }
            return decideGrantTarget(resource);
        }
        return AccessDecision.deny(CommonErrorCode.PARAM_INVALID, "群组资源不支持该动作");
    }

    /**
     * 校验群组授权目标：资产存在、生命周期可用、版本已过审且未下架。
     *
     * @param resource 资源引用
     * @return 判定结果
     */
    private AccessDecision decideGrantTarget(AccessResource resource) {
        if (!StringUtils.hasText(resource.getAssetId())) {
            return AccessDecision.deny(CommonErrorCode.PARAM_INVALID, "群组授权缺少资产 ID");
        }
        MarketAssets asset = marketAssetsService.getById(resource.getAssetId());
        if (asset == null) {
            return AccessDecision.deny(CommonErrorCode.NOT_FOUND, "资产不存在");
        }
        if (isOfflineOrDeprecated(asset.getLifecycle())) {
            return AccessDecision.deny(CommonErrorCode.ASSET_OFFLINE, "资产已下架");
        }
        if (StringUtils.hasText(resource.getVersionId())) {
            MarketAssetVersions version = marketAssetVersionsService.getById(resource.getVersionId());
            if (version == null || !asset.getAssetId().equals(version.getAssetId())) {
                return AccessDecision.deny(CommonErrorCode.NOT_FOUND, "版本不存在");
            }
            if (PublishResult.OFFLINE.getCode().equals(version.getPublishResult())) {
                return AccessDecision.deny(CommonErrorCode.ASSET_OFFLINE, "版本已下架");
            }
            if (!ModerationStatus.APPROVED.getCode().equals(version.getModerationStatus())) {
                return AccessDecision.deny(CommonErrorCode.AUTHORIZED_VERSION_NOT_APPROVED);
            }
            return AccessDecision.allow();
        }
        if (!hasApprovedAvailableVersion(asset.getAssetId())) {
            return AccessDecision.deny(CommonErrorCode.AUTHORIZED_VERSION_NOT_APPROVED);
        }
        return AccessDecision.allow();
    }

    /**
     * 判断资产是否作者本人。
     *
     * @param principal 主体
     * @param asset     资产
     * @return 是否作者
     */
    private boolean isOwner(AccessPrincipal principal, MarketAssets asset) {
        return principal.isUser() && StringUtils.hasText(asset.getPublisherId())
                && asset.getPublisherId().equals(principal.getUserId());
    }

    /**
     * 生命周期是否为不可用状态（下架/废弃）。
     *
     * @param lifecycle 生命周期编码
     * @return 下架或废弃返回 true
     */
    private boolean isOfflineOrDeprecated(String lifecycle) {
        return Lifecycle.OFFLINE.getCode().equals(lifecycle)
                || Lifecycle.DEPRECATED.getCode().equals(lifecycle);
    }

    /**
     * 判断资产是否存在已过审且未下架的版本。
     *
     * @param assetId 资产 ID
     * @return 存在返回 true
     */
    private boolean hasApprovedAvailableVersion(String assetId) {
        List<MarketAssetVersions> versions = marketAssetVersionsService.list(
                new LambdaQueryWrapper<MarketAssetVersions>()
                        .eq(MarketAssetVersions::getAssetId, assetId)
                        .eq(MarketAssetVersions::getModerationStatus, ModerationStatus.APPROVED.getCode()));
        return versions != null && versions.stream().anyMatch(this::isVersionAvailable);
    }

    /**
     * 版本是否已过审且未下架。
     *
     * @param version 版本
     * @return 可用返回 true
     */
    private boolean isVersionAvailable(MarketAssetVersions version) {
        return version != null
                && ModerationStatus.APPROVED.getCode().equals(version.getModerationStatus())
                && !PublishResult.OFFLINE.getCode().equals(version.getPublishResult());
    }

    /**
     * 判断用户是否群组成员。
     *
     * @param userId  用户 ID
     * @param groupId 群组 ID
     * @return 是成员返回 true
     */
    private boolean isGroupMember(String userId, String groupId) {
        if (!StringUtils.hasText(userId) || !StringUtils.hasText(groupId)) {
            return false;
        }
        long count = marketGroupMembersService.count(new LambdaQueryWrapper<MarketGroupMembers>()
                .eq(MarketGroupMembers::getGroupId, groupId)
                .eq(MarketGroupMembers::getUserId, userId));
        return count > 0;
    }

    /**
     * 判断用户是否通过成员所在群组获得资产授权。
     *
     * @param userId  用户 ID
     * @param assetId 资产 ID
     * @param version 指定版本，可为空
     * @return 有可用授权返回 true
     */
    private boolean hasUsableGroupGrantForUser(String userId, String assetId, MarketAssetVersions version) {
        List<MarketGroupMembers> members = marketGroupMembersService.list(
                new LambdaQueryWrapper<MarketGroupMembers>()
                        .eq(MarketGroupMembers::getUserId, userId));
        if (members == null || members.isEmpty()) {
            return false;
        }
        Set<String> groupIds = members.stream()
                .map(MarketGroupMembers::getGroupId)
                .filter(StringUtils::hasText)
                .collect(Collectors.toSet());
        return !groupIds.isEmpty() && hasUsableGrant(groupIds, assetId, version);
    }

    /**
     * 判断群组密钥所属群组是否对资产有可用授权。
     *
     * @param groupId 群组 ID
     * @param assetId 资产 ID
     * @param version 指定版本，可为空
     * @return 有可用授权返回 true
     */
    private boolean hasUsableGroupGrantForGroup(String groupId, String assetId, MarketAssetVersions version) {
        if (!StringUtils.hasText(groupId)) {
            return false;
        }
        MarketGroups group = marketGroupsService.getById(groupId);
        if (group == null) {
            return false;
        }
        return hasUsableGrant(Set.of(groupId), assetId, version);
    }

    /**
     * 判断指定群组集合是否对资产（及版本）有可用授权。
     *
     * @param groupIds 群组 ID 集合
     * @param assetId  资产 ID
     * @param version  指定版本，可为空
     * @return 有可用授权返回 true
     */
    private boolean hasUsableGrant(Collection<String> groupIds, String assetId, MarketAssetVersions version) {
        List<MarketGroupSkillGrants> grants = marketGroupSkillGrantsService.list(
                new LambdaQueryWrapper<MarketGroupSkillGrants>()
                        .in(MarketGroupSkillGrants::getGroupId, groupIds)
                        .eq(MarketGroupSkillGrants::getAssetId, assetId));
        if (grants == null || grants.isEmpty()) {
            return false;
        }
        for (MarketGroupSkillGrants grant : grants) {
            if (version != null) {
                // 版本已在前面判定为可访问，这里只需判断授权行是否覆盖该版本
                if (!StringUtils.hasText(grant.getVersionId())
                        || Objects.equals(version.getVersionId(), grant.getVersionId())) {
                    return true;
                }
                continue;
            }
            if (!StringUtils.hasText(grant.getVersionId())) {
                // 资产级请求且授权为全部版本；前序版本校验已确保存在可用的已过审版本
                return true;
            }
            MarketAssetVersions grantedVersion = marketAssetVersionsService.getById(grant.getVersionId());
            if (grantedVersion != null && assetId.equals(grantedVersion.getAssetId())
                    && isVersionAvailable(grantedVersion)) {
                return true;
            }
        }
        return false;
    }
}
