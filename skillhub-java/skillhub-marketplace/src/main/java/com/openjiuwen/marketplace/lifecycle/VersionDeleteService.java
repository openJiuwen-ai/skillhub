package com.openjiuwen.marketplace.lifecycle;

import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import com.baomidou.mybatisplus.core.conditions.Wrapper;
import com.baomidou.mybatisplus.extension.service.IService;
import com.openjiuwen.marketplace.storage.ArtifactStorageService;
import com.openjiuwen.marketplace.entity.*;
import com.openjiuwen.marketplace.service.*;
import com.openjiuwen.common.constant.TimeConstants;
import com.openjiuwen.common.data.entity.*;
import com.openjiuwen.common.data.query.AssetVersionScope;
import com.openjiuwen.common.data.service.*;
import com.openjiuwen.common.enums.*;
import com.openjiuwen.common.error.*;
import com.openjiuwen.common.publication.VersionDeletedEvent;
import com.openjiuwen.common.publication.AssetDeletedEvent;
import com.openjiuwen.common.search.AssetIndexChangedEvent;
import com.openjiuwen.common.security.ArtifactPrincipal;
import com.openjiuwen.common.security.SystemPermissionEvaluator;
import com.openjiuwen.common.storage.*;
import lombok.RequiredArgsConstructor;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.stereotype.Service;
import org.springframework.transaction.*;
import org.springframework.transaction.support.*;
import java.time.*;
import java.util.*;

/** 版本及废弃资产删除共用编排；数据库整体事务清理，跨模块关系和审计通过事务事件处理。 */
@Service
@RequiredArgsConstructor
@ConditionalOnProperty(name = "skillhub.storage.enabled", havingValue = "true")
public class VersionDeleteService {
    private final MarketAssetsService assets;
    private final MarketAssetVersionsService versions;
    private final MarketAssetFilesService files;
    private final MarketAssetScansService scans;
    private final MarketReviewRecordsService reviews;
    private final MarketReviewsService ratings;
    private final MarketFeedbacksService feedbacks;
    private final MarketAssetLikesService likes;
    private final MarketAssetStarsService stars;
    private final GitSourcesService gitSources;
    private final ArtifactStorageService objects;
    private final PlatformTransactionManager transactions;
    private final ApplicationEventPublisher events;
    /** 复用统一角色权限矩阵及账号状态检查，不信任请求中的角色或权限码。 */
    private final SystemPermissionEvaluator permissions;
    /** 通过共享用户契约确认作者或系统管理员，并记录实际登录者身份。 */
    private final UsersService users;

    /** 整体资产删除入口，所有版本共用一个独立事务；仅允许作者或系统管理员删除废弃资产。 */
    public AssetDeleteResponse deleteAsset(ArtifactPrincipal principal, AssetDeleteRequest request) {
        Objects.requireNonNull(request, "request");
        if (request.assetId() == null || request.assetId().isBlank() || request.assetId().length() > 50
                || request.assetId().chars().anyMatch(Character::isWhitespace)) {
            throw new BizException(CommonErrorCode.PARAM_INVALID, "资产ID不能为空、不能含空白且长度不能超过50");
        }
        if (TransactionSynchronizationManager.isActualTransactionActive()) {
            throw new IllegalStateException("资产删除不能加入外层事务");
        }
        requireManagePermission(principal);
        var transaction = new TransactionTemplate(transactions);
        transaction.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
        return Objects.requireNonNull(transaction.execute(status -> deleteAssetLocked(principal, request.assetId())));
    }

    /** 锁内先完整校验版本、对象路径和任务状态，再修改数据库；任何关联清理或审计失败整体回滚。 */
    private AssetDeleteResponse deleteAssetLocked(ArtifactPrincipal principal, String assetId) {
        var asset = assets.findForUpdate(assetId);
        if (asset == null) throw new BizException(CommonErrorCode.NOT_FOUND);
        String operatorId = requireOperator(principal, asset);
        if (!Lifecycle.DEPRECATED.getCode().equals(asset.getLifecycle())) {
            throw new BizException(CommonErrorCode.CONFLICT, "仅允许物理删除已废弃的资产");
        }
        var lockedVersions = versions.findAllForUpdate(assetId);
        checkGitNotSyncing(asset);
        // 按资产检查可覆盖无版本或残留任务的资产，不能在删除后才发现仍有工作任务。
        if (scans.count(Wrappers.<MarketAssetScans>lambdaQuery().eq(MarketAssetScans::getAssetId, assetId)
                .in(MarketAssetScans::getStatus, ScanStatus.PENDING.getCode(), ScanStatus.RUNNING.getCode())) > 0
                || reviews.count(Wrappers.<MarketReviewRecords>lambdaQuery().eq(MarketReviewRecords::getAssetId, assetId)
                .in(MarketReviewRecords::getStatus, ReviewStatus.SCANNING.getCode(), ReviewStatus.PENDING.getCode())) > 0) {
            throw new BizException(CommonErrorCode.CONFLICT, "资产仍有审核或扫描任务，暂不能删除");
        }
        for (var version : lockedVersions) {
            checkDeletable(asset, version);
            if (!StorageKeyBuilder.matchesPackage(assetId, version.getVersion(), version.getFilePath())) {
                throw new BizException(CommonErrorCode.BUSINESS_ERROR, "版本对象路径与资产或版本不匹配");
            }
        }
        Instant cleanupAfter = null;
        for (var version : lockedVersions) {
            removeVersionRows(version);
            Instant due = objects.deleteVersionAfterCommit(assetId, version.getVersion(), version.getFilePath());
            if (cleanupAfter == null || due.isAfter(cleanupAfter)) cleanupAfter = due;
        }
        // 清理本模块资产关系及已结束的残留任务；独立历史快照、下载/浏览流水不在删除范围。
        removeRows(scans, Wrappers.<MarketAssetScans>lambdaQuery().eq(MarketAssetScans::getAssetId, assetId));
        removeRows(reviews, Wrappers.<MarketReviewRecords>lambdaQuery().eq(MarketReviewRecords::getAssetId, assetId));
        removeAssetRows(assetId);
        events.publishEvent(new AssetDeletedEvent(assetId, asset.getName(), asset.getDisplayName(), lockedVersions.size(), operatorId));
        events.publishEvent(new AssetIndexChangedEvent(List.of(assetId)));
        return new AssetDeleteResponse(assetId, true, lockedVersions.size(), cleanupAfter != null,
                cleanupAfter == null ? null : LocalDateTime.ofInstant(cleanupAfter, TimeConstants.ZONE));
    }

    /**
     * 事务外定位资产，再按资产、版本顺序锁定并删除，避免等待锁前的旧快照决定结果。
     * @param principal 已验证的登录用户身份，不能以客户端操作者字段替代
     * @param request 已校验的版本ID和删除资产确认标记
     * @return 仅表示数据库已删除及对象清理已登记；不存在返回404，忙碌或未确认返回409
     */
    public VersionDeleteResponse delete(ArtifactPrincipal principal, VersionDeleteRequest request) {
        Objects.requireNonNull(request, "request");
        if (TransactionSynchronizationManager.isActualTransactionActive()) throw new IllegalStateException("版本删除不能加入外层事务");
        requireManagePermission(principal);
        var located = versions.getById(request.versionId());
        if (located == null) throw new BizException(CommonErrorCode.NOT_FOUND);
        var transaction = new TransactionTemplate(transactions);
        transaction.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
        return Objects.requireNonNull(transaction.execute(status -> deleteLocked(principal, located.getAssetId(), request)));
    }

    /** 锁内重新检查，清理任务先确认登记再允许数据库提交，失败产生的任务靠执行时回表保护。 */
    private VersionDeleteResponse deleteLocked(ArtifactPrincipal principal, String assetId, VersionDeleteRequest request) {
        var asset = assets.findForUpdate(assetId);
        if (asset == null) throw new BizException(CommonErrorCode.NOT_FOUND);
        var version = versions.findForUpdate(request.versionId());
        if (version == null || !assetId.equals(version.getAssetId())) throw new BizException(CommonErrorCode.NOT_FOUND);
        // 锁内复核当前身份、角色及资产归属，不能借最后版本确认标记绕过权限。
        String operatorId = requireOperator(principal, asset);
        checkDeletable(asset, version);
        boolean last = versions.count(Wrappers.<MarketAssetVersions>lambdaQuery().eq(MarketAssetVersions::getAssetId, assetId)) == 1;
        if (last && !Boolean.TRUE.equals(request.confirmDeleteAsset())) {
            throw new BizException(CommonErrorCode.CONFLICT, "这是最后一个版本，删除将同时删除资产，请明确确认");
        }
        return removeLocked(asset, version, last, operatorId, false);
    }

    /**
     * 后台任务专用内部方法，未暴露HTTP；在同一事务内重查草稿与时间，不能复用人工确认标记绕过保护。
     * @param versionId 扫描得到的候选版本ID
     * @param cutoff 固定截止时间，必须早于当前时间至少30天
     * @param checkLease 任务租约检查，获取行锁后及提交前再次执行，失锁使当前事务回滚
     * @return 实际删除为true；记录消失、已更新/送审、最后版本属于非草稿资产时为false
     */
    public boolean deleteExpiredDraft(String versionId, LocalDateTime cutoff, Runnable checkLease) {
        Objects.requireNonNull(versionId, "versionId"); Objects.requireNonNull(cutoff, "cutoff"); Objects.requireNonNull(checkLease, "checkLease");
        if (cutoff.isAfter(LocalDateTime.now(TimeConstants.ZONE).minusDays(30))) throw new BizException(CommonErrorCode.PARAM_INVALID, "草稿清理不能缩短30天保留期");
        if (TransactionSynchronizationManager.isActualTransactionActive()) throw new IllegalStateException("草稿删除不能加入外层事务");
        var located = versions.getById(versionId);
        if (located == null) return false;
        var transaction = new TransactionTemplate(transactions);
        transaction.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
        return Boolean.TRUE.equals(transaction.execute(status -> {
            var asset = assets.findForUpdate(located.getAssetId());
            if (asset == null) return false;
            var version = versions.findForUpdate(versionId);
            checkLease.run();
            if (version == null || !asset.getAssetId().equals(version.getAssetId())
                    || !ModerationStatus.DRAFT.getCode().equals(version.getModerationStatus())
                    || !PublishResult.PENDING.getCode().equals(version.getPublishResult()) || version.getReviewRecordId() != null
                    || version.getUpdateTime() == null || !version.getUpdateTime().isBefore(cutoff)) return false;
            // 未提交草稿不应有任何审核记录；运行中的扫描及Git同步继续复用人工删除的前置保护。
            if (reviews.count(Wrappers.<MarketReviewRecords>lambdaQuery().eq(MarketReviewRecords::getVersionId, versionId)) > 0) return false;
            checkDeletable(asset, version);
            boolean last = versions.count(Wrappers.<MarketAssetVersions>lambdaQuery().eq(MarketAssetVersions::getAssetId, asset.getAssetId())) == 1;
            if (last && !Lifecycle.DRAFT.getCode().equals(asset.getLifecycle())) return false;
            removeLocked(asset, version, last, null, true);
            checkLease.run();
            return true;
        }));
    }

    /** 人工和后台删除共用级联与对象排队；调用方须持有行锁，人工传入可信操作者，后台保留空用户身份。 */
    private VersionDeleteResponse removeLocked(MarketAssets asset, MarketAssetVersions version, boolean last,
            String operatorId, boolean draftCleanup) {
        String assetId = asset.getAssetId();
        if (!StorageKeyBuilder.matchesPackage(assetId, version.getVersion(), version.getFilePath())) {
            throw new BizException(CommonErrorCode.BUSINESS_ERROR, "版本对象路径与资产或版本不匹配");
        }
        removeVersionRows(version);
        if (last) {
            removeAssetRows(assetId);
        }
        // Redis不可用则回滚。没有事务外的S3调用，7天后由治理任务回表确认再物理删除。
        Instant cleanupAfter = objects.deleteVersionAfterCommit(assetId, version.getVersion(), version.getFilePath());
        events.publishEvent(new VersionDeletedEvent(assetId, version.getVersionId(), asset.getName(), asset.getDisplayName(),
                version.getVersion(), last, operatorId, draftCleanup));
        events.publishEvent(new AssetIndexChangedEvent(List.of(assetId)));
        var available = !last && Lifecycle.PUBLISHED.getCode().equals(asset.getLifecycle())
                ? versions.findLatestAvailable(List.of(new AssetVersionScope(assetId, true, Set.of()))) : List.<MarketAssetVersions>of();
        var effective = available.isEmpty() ? null : available.get(0);
        return new VersionDeleteResponse(assetId, version.getVersionId(), version.getVersion(), last,
                effective == null ? null : effective.getVersionId(), effective == null ? null : effective.getVersion(), true,
                LocalDateTime.ofInstant(cleanupAfter, TimeConstants.ZONE));
    }

    /** 人工删除及业务直调均要求真实用户及asset.manage_own权限，在读取版本前阻断无效身份。 */
    private void requireManagePermission(ArtifactPrincipal principal) {
        if (principal == null || principal.userId() == null) {
            throw new BizException(principal != null && principal.groupId() != null
                    ? CommonErrorCode.FORBIDDEN : CommonErrorCode.UNAUTHORIZED);
        }
        permissions.require(principal, RolePermissions.ASSET_MANAGE_OWN);
    }

    /** 作者仅能删除自己的版本；管理员角色从共享用户表读取，审计记录实际登录者本人。 */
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

    /** 审核、扫描和Git同步进行中拒绝删除；其余已知版本状态允许删除，不要求先下架。 */
    private void checkDeletable(MarketAssets asset, MarketAssetVersions version) {
        if (!StringCodeEnums.isValidCode(Lifecycle.class, asset.getLifecycle())) {
            throw new BizException(CommonErrorCode.CONFLICT, "资产生命周期不合法，暂不能删除");
        }
        boolean known = StringCodeEnums.isValidCode(ModerationStatus.class, version.getModerationStatus())
                && StringCodeEnums.isValidCode(PublishResult.class, version.getPublishResult());
        if (!known || ModerationStatus.PENDING.getCode().equals(version.getModerationStatus())
                || (PublishResult.PENDING.getCode().equals(version.getPublishResult()) && !ModerationStatus.DRAFT.getCode().equals(version.getModerationStatus()))) {
            throw new BizException(CommonErrorCode.CONFLICT, "版本审核或发布进行中，暂不能删除");
        }
        if (scans.count(Wrappers.<MarketAssetScans>lambdaQuery().eq(MarketAssetScans::getVersionId, version.getVersionId())
                .in(MarketAssetScans::getStatus, ScanStatus.PENDING.getCode(), ScanStatus.RUNNING.getCode())) > 0
                || reviews.count(Wrappers.<MarketReviewRecords>lambdaQuery().eq(MarketReviewRecords::getVersionId, version.getVersionId())
                .in(MarketReviewRecords::getStatus, ReviewStatus.SCANNING.getCode(), ReviewStatus.PENDING.getCode())) > 0) {
            throw new BizException(CommonErrorCode.CONFLICT, "版本仍有审核或扫描任务，暂不能删除");
        }
        checkGitNotSyncing(asset);
    }

    /** 整体删除无版本资产时也要阻止Git同步中删除，不删除共享Git源。 */
    private void checkGitNotSyncing(MarketAssets asset) {
        if (asset.getGitSourceId() != null) {
            var source = gitSources.getById(asset.getGitSourceId());
            if (source != null && GitSyncStatus.SYNCING.getCode().equals(source.getLastIndexStatus())) {
                throw new BizException(CommonErrorCode.CONFLICT, "Git源同步中，暂不能删除版本");
            }
        }
    }

    /** 人工版本删除、过期草稿与整体删除共用版本级联，执行中任务须由调用方预先拒绝。 */
    private void removeVersionRows(MarketAssetVersions version) {
        removeRows(files, Wrappers.<MarketAssetFiles>lambdaQuery().eq(MarketAssetFiles::getVersionId, version.getVersionId()));
        removeRows(scans, Wrappers.<MarketAssetScans>lambdaQuery().eq(MarketAssetScans::getVersionId, version.getVersionId()));
        removeRows(reviews, Wrappers.<MarketReviewRecords>lambdaQuery().eq(MarketReviewRecords::getVersionId, version.getVersionId()));
        if (!versions.removeById(version.getVersionId())) throw new BizException(CommonErrorCode.CONFLICT, "版本已变化，请重新查询");
    }

    /** 整体删除或最后版本删除共用资产关系清理，审计与统计保留，不访问其他模块私有表。 */
    private void removeAssetRows(String assetId) {
        removeRows(ratings, Wrappers.<MarketReviews>lambdaQuery().eq(MarketReviews::getAssetId, assetId));
        removeRows(feedbacks, Wrappers.<MarketFeedbacks>lambdaQuery().eq(MarketFeedbacks::getAssetId, assetId));
        removeRows(likes, Wrappers.<MarketAssetLikes>lambdaQuery().eq(MarketAssetLikes::getAssetId, assetId));
        removeRows(stars, Wrappers.<MarketAssetStars>lambdaQuery().eq(MarketAssetStars::getAssetId, assetId));
        if (!assets.removeById(assetId)) throw new BizException(CommonErrorCode.CONFLICT, "资产已变化，请重新查询");
    }

    /** remove返回false可能表示没有匹配行；回表确认无残留，禁止关联删除静默失败后仍删除主记录。 */
    private <T> void removeRows(IService<T> service, Wrapper<T> condition) {
        service.remove(condition);
        if (service.count(condition) != 0) throw new BizException(CommonErrorCode.INTERNAL_ERROR, "版本关联数据清理未完成");
    }
}
