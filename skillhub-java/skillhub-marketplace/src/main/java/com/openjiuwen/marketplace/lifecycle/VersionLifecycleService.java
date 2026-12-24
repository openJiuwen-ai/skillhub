package com.openjiuwen.marketplace.lifecycle;

import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import com.openjiuwen.common.constant.TimeConstants;
import com.openjiuwen.common.data.entity.*;
import com.openjiuwen.common.data.query.AssetVersionScope;
import com.openjiuwen.common.data.service.*;
import com.openjiuwen.common.enums.*;
import com.openjiuwen.common.error.*;
import com.openjiuwen.common.publication.VersionLifecycleChangedEvent;
import com.openjiuwen.common.search.AssetIndexChangedEvent;
import com.openjiuwen.common.security.ArtifactPrincipal;
import com.openjiuwen.common.security.SystemPermissionEvaluator;
import lombok.RequiredArgsConstructor;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.stereotype.Service;
import org.springframework.transaction.*;
import org.springframework.transaction.support.*;
import java.time.LocalDateTime;
import java.util.*;

/** 单版本下架/恢复编排；只修改发布结果，事务审计失败回滚，索引通过提交后事件刷新，不访问对象存储。 */
@Service
@RequiredArgsConstructor
public class VersionLifecycleService {
    private final MarketAssetsService assets;
    private final MarketAssetVersionsService versions;
    private final PlatformTransactionManager transactions;
    private final ApplicationEventPublisher events;
    /** 复用统一角色权限矩阵及账号状态检查，不从请求体取得权限码或角色。 */
    private final SystemPermissionEvaluator permissions;
    /** 通过共享用户契约读取当前角色，区分资产作者和系统管理员。 */
    private final UsersService users;

    /**
     * 定位资产后开启独立写事务，按资产、版本顺序加锁；不加入调用方已建立的读快照。
     * @param principal 已验证的登录用户身份，不能用请求体操作者字段代替
     * @param request 已校验的版本ID及动作
     * @return 状态与有效版本；重复动作changed=false，不产生审计或索引事件
     */
    public VersionLifecycleResponse change(ArtifactPrincipal principal, VersionLifecycleRequest request) {
        Objects.requireNonNull(request, "request");
        Objects.requireNonNull(request.status(), "status");
        if (TransactionSynchronizationManager.isActualTransactionActive()) {
            throw new IllegalStateException("版本状态编排不能加入外层事务");
        }
        requireManagePermission(principal);
        var located = versions.getById(request.versionId());
        if (located == null) throw new BizException(CommonErrorCode.NOT_FOUND);
        var transaction = new TransactionTemplate(transactions);
        transaction.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
        return Objects.requireNonNull(transaction.execute(status -> changeLocked(principal, located.getAssetId(), request)));
    }

    /** 状态、有效版本与审计事件在同一事务中处理；更新明确限定审核及旧发布状态，禁止实体全量回写。 */
    private VersionLifecycleResponse changeLocked(ArtifactPrincipal principal, String assetId, VersionLifecycleRequest request) {
        var asset = assets.findForUpdate(assetId);
        if (asset == null) throw new BizException(CommonErrorCode.NOT_FOUND);
        var version = versions.findForUpdate(request.versionId());
        if (version == null || !assetId.equals(version.getAssetId())) throw new BizException(CommonErrorCode.NOT_FOUND);
        // 锁内重新检查身份及资产归属，重复请求也必须授权，不能借幂等分支绕过权限。
        String operatorId = requireOperator(principal, asset);
        checkState(asset, version);
        var target = request.status().targetResult();
        var previous = PublishResult.fromCode(version.getPublishResult());
        boolean changed = target != previous;
        if (changed) {
            boolean updated = versions.update(Wrappers.<MarketAssetVersions>lambdaUpdate()
                    .eq(MarketAssetVersions::getVersionId, version.getVersionId())
                    .eq(MarketAssetVersions::getAssetId, assetId)
                    .eq(MarketAssetVersions::getModerationStatus, ModerationStatus.APPROVED.getCode())
                    .eq(MarketAssetVersions::getPublishResult, previous.getCode())
                    .set(MarketAssetVersions::getPublishResult, target.getCode())
                    .set(MarketAssetVersions::getUpdateBy, operatorId)
                    .set(MarketAssetVersions::getUpdateTime, LocalDateTime.now(TimeConstants.ZONE)));
            if (!updated) throw new BizException(CommonErrorCode.CONFLICT, "版本状态已变化，请重新查询后操作");
            events.publishEvent(new VersionLifecycleChangedEvent(assetId, version.getVersionId(), asset.getName(),
                    asset.getDisplayName(), version.getVersion(), previous, target, operatorId));
            // 现有监听器在提交后入补偿队列；回滚不会触发重建，不在事务中调用Milvus或embedding。
            events.publishEvent(new AssetIndexChangedEvent(List.of(assetId)));
        }
        // 复用唯一的状态过滤及稳定排序；恢复不会更改创建时间，也不会下架其他版本。
        var available = Lifecycle.PUBLISHED.getCode().equals(asset.getLifecycle())
                ? versions.findLatestAvailable(List.of(new AssetVersionScope(assetId, true, Set.of()))) : List.<MarketAssetVersions>of();
        var effective = available.isEmpty() ? null : available.get(0);
        return new VersionLifecycleResponse(assetId, version.getVersionId(), version.getVersion(), target,
                effective == null ? null : effective.getVersionId(), effective == null ? null : effective.getVersion(), changed);
    }

    /** 接口和业务直调均要求真实用户及asset.manage_own权限，在读取版本前阻断无效身份。 */
    private void requireManagePermission(ArtifactPrincipal principal) {
        if (principal == null || principal.userId() == null) {
            throw new BizException(principal != null && principal.groupId() != null
                    ? CommonErrorCode.FORBIDDEN : CommonErrorCode.UNAUTHORIZED);
        }
        permissions.require(principal, RolePermissions.ASSET_MANAGE_OWN);
    }

    /** 作者只管理自己的资产；管理员角色从共享用户表读取，实际登录者作为更新及审计操作者。 */
    private String requireOperator(ArtifactPrincipal principal, MarketAssets asset) {
        requireManagePermission(principal);
        var user = users.getById(principal.userId());
        if (user == null || !principal.userId().equals(user.getUserId())
                || !UserStatus.ACTIVE.getCode().equals(user.getStatus())
                || !StringCodeEnums.isValidCode(UserRole.class, user.getRoleCode())) {
            throw new BizException(CommonErrorCode.UNAUTHORIZED);
        }
        if (!principal.userId().equals(asset.getPublisherId()) && !UserRole.SYSTEM_ADMIN.getCode().equals(user.getRoleCode())) {
            throw new BizException(CommonErrorCode.FORBIDDEN);
        }
        return principal.userId();
    }

    /** 只允许已过审且成功上架或已下架的版本互转；恢复版本不恢复资产，废弃资产保持终态。 */
    private void checkState(MarketAssets asset, MarketAssetVersions version) {
        if (Lifecycle.DEPRECATED.getCode().equals(asset.getLifecycle())) throw new BizException(CommonErrorCode.ASSET_OFFLINE);
        if (!Lifecycle.PUBLISHED.getCode().equals(asset.getLifecycle()) && !Lifecycle.OFFLINE.getCode().equals(asset.getLifecycle())) {
            throw new BizException(CommonErrorCode.CONFLICT, "资产当前生命周期不允许版本下架或恢复");
        }
        if (!ModerationStatus.APPROVED.getCode().equals(version.getModerationStatus())
                || (!PublishResult.SUCCESS.getCode().equals(version.getPublishResult()) && !PublishResult.OFFLINE.getCode().equals(version.getPublishResult()))) {
            throw new BizException(CommonErrorCode.CONFLICT, "仅允许已审核通过且已上架或已下架的版本执行此操作");
        }
    }
}
