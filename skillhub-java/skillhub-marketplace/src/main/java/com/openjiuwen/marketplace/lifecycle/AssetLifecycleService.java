package com.openjiuwen.marketplace.lifecycle;

import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import com.openjiuwen.common.constant.TimeConstants;
import com.openjiuwen.common.data.entity.MarketAssetVersions;
import com.openjiuwen.common.data.entity.MarketAssets;
import com.openjiuwen.common.data.query.AssetVersionScope;
import com.openjiuwen.common.data.service.MarketAssetVersionsService;
import com.openjiuwen.common.data.service.MarketAssetsService;
import com.openjiuwen.common.data.service.UsersService;
import com.openjiuwen.common.enums.Lifecycle;
import com.openjiuwen.common.enums.RolePermissions;
import com.openjiuwen.common.enums.StringCodeEnums;
import com.openjiuwen.common.enums.UserRole;
import com.openjiuwen.common.enums.UserStatus;
import com.openjiuwen.common.error.BizException;
import com.openjiuwen.common.error.CommonErrorCode;
import com.openjiuwen.common.publication.AssetLifecycleChangedEvent;
import com.openjiuwen.common.search.AssetIndexChangedEvent;
import com.openjiuwen.common.security.ArtifactPrincipal;
import com.openjiuwen.common.security.SystemPermissionEvaluator;
import lombok.RequiredArgsConstructor;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.transaction.support.TransactionTemplate;

import java.time.LocalDateTime;
import java.util.Arrays;
import java.util.List;
import java.util.Objects;
import java.util.Set;

/** 资产状态机编排，只修改生命周期；保留所有版本、对象和授权，审计失败整体回滚。 */
@Service
@RequiredArgsConstructor
public class AssetLifecycleService {
    private final MarketAssetsService assets;
    private final MarketAssetVersionsService versions;
    private final PlatformTransactionManager transactions;
    private final ApplicationEventPublisher events;
    /** 复用统一角色权限矩阵及账号状态校验，不使用客户端传入的权限或角色。 */
    private final SystemPermissionEvaluator permissions;
    /** 通过共享用户契约确认当前作者或管理员身份，并记录真实操作者。 */
    private final UsersService users;

    /**
     * 在独立事务内锁定资产，复用版本管理的资产锁顺序，避免旧快照覆盖并发结果。
     * @param principal 已验证的登录用户身份，不能由请求体操作者字段代替
     * @param request 已校验的资产ID和目标动作
     * @return 实际状态、有效版本及幂等标记；非法转换409，资产不存在404
     */
    public AssetLifecycleResponse change(ArtifactPrincipal principal, AssetLifecycleRequest request) {
        Objects.requireNonNull(request, "request");
        Objects.requireNonNull(request.status(), "status");
        if (request.assetId() == null || request.assetId().isBlank() || request.assetId().length() > 50) {
            throw new BizException(CommonErrorCode.PARAM_INVALID, "资产ID不能为空且长度不能超过50");
        }
        if (TransactionSynchronizationManager.isActualTransactionActive()) {
            throw new IllegalStateException("资产状态编排不能加入外层事务");
        }
        requireManagePermission(principal);
        var transaction = new TransactionTemplate(transactions);
        transaction.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
        return Objects.requireNonNull(transaction.execute(status -> changeLocked(principal, request)));
    }

    /** 状态及提交前审计共同提交，索引事件复用现有提交后补偿流程，不调用对象存储或模型。 */
    private AssetLifecycleResponse changeLocked(ArtifactPrincipal principal, AssetLifecycleRequest request) {
        var asset = assets.findForUpdate(request.assetId());
        if (asset == null) throw new BizException(CommonErrorCode.NOT_FOUND);
        // 锁内复核当前身份、角色与资产归属，重复请求也必须授权，不能通过幂等分支绕过权限。
        String operatorId = requireOperator(principal, asset);
        var previous = Arrays.stream(Lifecycle.values()).filter(value -> value.getCode().equals(asset.getLifecycle()))
                .findFirst().orElseThrow(() -> new BizException(CommonErrorCode.CONFLICT, "资产当前生命周期不合法"));
        var target = request.status().getTargetLifecycle();
        checkTransition(previous, target);
        boolean changed = previous != target;
        if (changed) {
            boolean updated = assets.update(Wrappers.<MarketAssets>lambdaUpdate()
                    .eq(MarketAssets::getAssetId, asset.getAssetId())
                    .eq(MarketAssets::getLifecycle, previous.getCode())
                    .set(MarketAssets::getLifecycle, target.getCode())
                    .set(MarketAssets::getUpdateBy, operatorId)
                    .set(MarketAssets::getUpdateTime, LocalDateTime.now(TimeConstants.ZONE)));
            if (!updated) throw new BizException(CommonErrorCode.CONFLICT, "资产状态已变化，请重新查询后操作");
            events.publishEvent(new AssetLifecycleChangedEvent(asset.getAssetId(), asset.getName(), asset.getDisplayName(),
                    previous, target, operatorId));
            events.publishEvent(new AssetIndexChangedEvent(List.of(asset.getAssetId())));
        }
        // 恢复只重新计算有效版本，不恢复单独下架的版本，也不绕过审核或新增持久化指针。
        var available = target == Lifecycle.PUBLISHED
                ? versions.findLatestAvailable(List.of(new AssetVersionScope(asset.getAssetId(), true, Set.of())))
                : List.<MarketAssetVersions>of();
        var effective = available.isEmpty() ? null : available.get(0);
        return new AssetLifecycleResponse(asset.getAssetId(), previous, target,
                effective == null ? null : effective.getVersionId(), effective == null ? null : effective.getVersion(), changed);
    }

    /** HTTP及业务直调均要求真实用户和asset.manage_own权限，在读取资产前阻断无效身份。 */
    private void requireManagePermission(ArtifactPrincipal principal) {
        if (principal == null || principal.userId() == null) {
            throw new BizException(principal != null && principal.groupId() != null
                    ? CommonErrorCode.FORBIDDEN : CommonErrorCode.UNAUTHORIZED);
        }
        permissions.require(principal, RolePermissions.ASSET_MANAGE_OWN);
    }

    /** 作者仅能管理自己的资产；管理员角色读取当前用户记录，更新及审计均使用实际登录者ID。 */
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

    /** V3.1仅允许published到offline/deprecated及offline到published；相同目标幂等，废弃为终态。 */
    private void checkTransition(Lifecycle previous, Lifecycle target) {
        if (previous == target) return;
        if (previous == Lifecycle.PUBLISHED && (target == Lifecycle.OFFLINE || target == Lifecycle.DEPRECATED)) return;
        if (previous == Lifecycle.OFFLINE && target == Lifecycle.PUBLISHED) return;
        throw new BizException(CommonErrorCode.CONFLICT, previous == Lifecycle.DEPRECATED
                ? "废弃资产不可恢复或下架" : "资产当前生命周期不允许执行此操作");
    }
}
