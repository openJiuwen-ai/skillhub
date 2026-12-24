package com.openjiuwen.marketplace.publication;

import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import com.openjiuwen.marketplace.entity.MarketAssetFiles;
import com.openjiuwen.marketplace.service.MarketAssetFilesService;
import com.openjiuwen.marketplace.storage.*;
import com.openjiuwen.marketplace.validation.*;
import com.openjiuwen.common.constant.TimeConstants;
import com.openjiuwen.common.data.entity.*;
import com.openjiuwen.common.data.service.*;
import com.openjiuwen.common.enums.*;
import com.openjiuwen.common.error.*;
import com.openjiuwen.common.id.UlidGenerator;
import com.openjiuwen.common.publication.AssetPublicationSubmittedEvent;
import com.openjiuwen.common.search.AssetIndexChangedEvent;
import com.openjiuwen.common.security.ArtifactPrincipal;
import com.openjiuwen.common.redis.RedisKeyConstants;
import com.openjiuwen.marketplace.review.support.ReviewOperationLockGuard;
import lombok.RequiredArgsConstructor;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.*;
import org.springframework.transaction.support.*;
import java.io.*;
import java.nio.charset.StandardCharsets;
import java.time.LocalDateTime;
import java.util.*;

/** 上传发布与草稿保存共用编排；对象先写、数据库原子落库，草稿不送审，失败按本次上传所有权补偿。 */
@Service
@RequiredArgsConstructor
@ConditionalOnProperty(name = "skillhub.storage.enabled", havingValue = "true")
public class AssetPublicationService {
    private final PublicationPublisherProvider publishers;
    private final MarketAssetsService assets;
    private final MarketAssetVersionsService versions;
    private final MarketCategoriesService categories;
    private final MarketAssetFilesService files;
    private final ArtifactStorageService artifacts;
    private final StagedPackageValidationService validation;
    private final ReviewSubmissionService review;
    private final PlatformTransactionManager transactions;
    private final ApplicationEventPublisher events;
    private final AssetPublicationConflictChecker conflicts;
    /** 复用审核配置写锁，流程快照和送审登记覆盖到事务提交。 */
    private final ReviewOperationLockGuard reviewLocks;

    /**
     * 受理首次发布或已发布资产的新版本；原始流由调用方关闭，不允许运行在外层事务中。
     * @param principal 由入口解析的可信登录用户，发布归属及权限只采用此主体
     * @param input 完整ZIP输入流
     * @param filename 原始文件名
     * @param options 分类、可见性、版本说明和可选流程等表单参数
     * @return 持久化受理结果，不代表审核通过
     */
    public PublicationResponse publish(ArtifactPrincipal principal, InputStream input, String filename, PublicationOptions options) {
        Objects.requireNonNull(options, "options");
        if (options.getVersionId() != null) throw new BizException(CommonErrorCode.PARAM_INVALID, "已有草稿请使用草稿送审入口");
        var saved = save(principal, input, filename, options, options.getFlowId(), SaveMode.PUBLISH);
        var metadata = saved.metadata();
        return new PublicationResponse(saved.assetId(), saved.versionId(), saved.reviewRecordId(), metadata.assetType(),
                metadata.name(), metadata.version(), ModerationStatus.PENDING, PublishResult.PENDING, ReviewStatus.SCANNING,
                metadata.files().size(), metadata.fileSize(), metadata.artifactSha256());
    }

    /**
     * 仅为首次创建的未送审草稿资产保存新草稿版本；已发布资产更新必须直接送审。
     * @param principal 由入口解析的可信登录用户，草稿归属及权限只采用此主体
     * @param input 完整ZIP流，由调用方关闭
     * @param filename 原始ZIP文件名
     * @param options 资产ID、显式标签、分类、可见性和变更说明，不接受发布者或状态字段
     * @return 保存成功的草稿标识与整包指纹；版本冲突抛出409
     */
    public DraftResponse saveDraft(ArtifactPrincipal principal, InputStream input, String filename, DraftSaveOptions options) {
        var saved = save(principal, input, filename, options, null, SaveMode.DRAFT);
        var metadata = saved.metadata();
        return new DraftResponse(saved.assetId(), saved.versionId(), metadata.assetType(), metadata.name(), metadata.version(),
                ModerationStatus.DRAFT, PublishResult.PENDING, metadata.files().size(), metadata.fileSize(), metadata.artifactSha256());
    }

    /**
     * 提交本人已保存的新建资产草稿；复用原版本、ZIP和文件清单，不上传或删除已有对象。
     * 按全局标识复查历史草稿的归属冲突，版本状态、审核记录和扫描任务在同一短事务中提交。
     */
    public PublicationResponse submitDraft(ArtifactPrincipal principal, PublicationOptions options) {
        if (TransactionSynchronizationManager.isActualTransactionActive()) {
            throw new IllegalStateException("草稿送审不能加入外层事务");
        }
        Objects.requireNonNull(options, "options");
        String publisherId = publishers.publisherId(principal);
        if (options.getAssetId() == null || options.getVersionId() == null) {
            throw new BizException(CommonErrorCode.PARAM_INVALID, "提交草稿必须提供assetId和versionId");
        }
        var asset = assets.getById(options.getAssetId());
        if (asset == null) throw new BizException(CommonErrorCode.NOT_FOUND);
        checkExisting(publisherId, asset, options, SaveMode.DRAFT);
        var draft = versions.getById(options.getVersionId());
        checkSubmittable(asset.getAssetId(), draft);
        conflicts.requireNameAvailable(asset.getName(), asset.getAssetId());
        // 存储只读检查在锁外完成。加锁顺序与首次发布一致：标识锁、审核配置锁、数据库行锁。
        artifacts.verifyStoredPackage(asset.getAssetId(), draft.getVersion(), draft.getFilePath(), draft.getFileSize(), draft.getArtifactSha256());
        String identifierKey = identifierLockKey(asset.getName());
        String identifierLock = lockIdentifier(identifierKey);
        String lock = null;
        try {
            lock = reviewLocks.lockOrThrow(RedisKeyConstants.LOCK_REVIEW_WRITE);
            var transaction = new TransactionTemplate(transactions);
            transaction.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
            return Objects.requireNonNull(transaction.execute(status -> {
                if (!publisherId.equals(publishers.publisherId(principal))) {
                    throw new BizException(CommonErrorCode.CONFLICT, "发布者身份已变化，请重试");
                }
                // 所有资产写操作保持资产 -> 版本的行锁顺序，重复或并发送审只有一次成功。
                var current = assets.findForUpdate(asset.getAssetId());
                if (current == null) throw new BizException(CommonErrorCode.NOT_FOUND);
                checkExisting(publisherId, current, options, SaveMode.DRAFT);
                if (!asset.getName().equals(current.getName())) {
                    throw new BizException(CommonErrorCode.CONFLICT, "草稿资产标识已变化，请重新提交");
                }
                conflicts.requireNameAvailable(current.getName(), current.getAssetId());
                var version = versions.findForUpdate(draft.getVersionId());
                checkSubmittable(current.getAssetId(), version);
                if (AssetType.SKILL.getCode().equals(current.getAssetType())) {
                    // 新规则不兼容旧草稿；锁内核对原文件清单，不重新打包或覆盖已有对象。
                    SkillFlatPackageFormat.requirePaths(files.findByVersion(version.getVersionId()).stream()
                            .map(MarketAssetFiles::getPath).toList());
                }
                if (!Objects.equals(draft.getVersion(), version.getVersion()) || !Objects.equals(draft.getFilePath(), version.getFilePath())
                        || !Objects.equals(draft.getFileSize(), version.getFileSize())
                        || !Objects.equals(draft.getArtifactSha256(), version.getArtifactSha256())) {
                    throw new BizException(CommonErrorCode.CONFLICT, "草稿包已变化，请重新提交");
                }
                var plan = review.prepare(options.getFlowId());
                var now = LocalDateTime.now(TimeConstants.ZONE);
                String reviewId = UlidGenerator.next();
                review.enqueue(reviewId, current.getAssetId(), version.getVersionId(), publisherId, plan, now);
                saved(versions.update(Wrappers.<MarketAssetVersions>lambdaUpdate().eq(MarketAssetVersions::getVersionId, version.getVersionId())
                        .eq(MarketAssetVersions::getModerationStatus, ModerationStatus.DRAFT.getCode())
                        .eq(MarketAssetVersions::getPublishResult, PublishResult.PENDING.getCode()).isNull(MarketAssetVersions::getReviewRecordId)
                        .set(MarketAssetVersions::getModerationStatus, ModerationStatus.PENDING.getCode())
                        .set(MarketAssetVersions::getReviewRecordId, reviewId)
                        .set(MarketAssetVersions::getChangelog, options.getChangelog() == null ? version.getChangelog() : options.getChangelog())
                        .set(MarketAssetVersions::getUpdateBy, publisherId).set(MarketAssetVersions::getUpdateTime, now)));
                saved(assets.update(Wrappers.<MarketAssets>lambdaUpdate().eq(MarketAssets::getAssetId, current.getAssetId())
                        .set(MarketAssets::getUpdateBy, publisherId).set(MarketAssets::getUpdateTime, now)));
                events.publishEvent(new AssetPublicationSubmittedEvent(current.getAssetId(), version.getVersionId(), reviewId,
                        publisherId, current.getName(), current.getDisplayName(), version.getVersion()));
                events.publishEvent(new AssetIndexChangedEvent(List.of(current.getAssetId())));
                return new PublicationResponse(current.getAssetId(), version.getVersionId(), reviewId,
                        AssetType.fromCode(current.getAssetType()), current.getName(), version.getVersion(),
                        ModerationStatus.PENDING, PublishResult.PENDING, ReviewStatus.SCANNING,
                        files.findByVersion(version.getVersionId()).size(), version.getFileSize(), version.getArtifactSha256());
            }));
        } finally {
            try {
                reviewLocks.unlockAfterTransaction(RedisKeyConstants.LOCK_REVIEW_WRITE, lock);
            } finally {
                reviewLocks.unlockAfterTransaction(identifierKey, identifierLock);
            }
        }
    }

    /** 仅本人新建资产的未送审草稿可提交；不能借版本ID读取其他资产或重复创建审核记录。 */
    private void checkSubmittable(String assetId, MarketAssetVersions version) {
        if (version == null || !assetId.equals(version.getAssetId())) throw new BizException(CommonErrorCode.NOT_FOUND);
        if (!ModerationStatus.DRAFT.getCode().equals(version.getModerationStatus())
                || !PublishResult.PENDING.getCode().equals(version.getPublishResult()) || version.getReviewRecordId() != null) {
            throw new BizException(CommonErrorCode.CONFLICT, "仅未送审的草稿版本可提交审核");
        }
    }

    /** 校验、对象隔离转正和短事务写入唯一实现；草稿模式完全跳过审核能力。 */
    private SavedPackage save(ArtifactPrincipal principal, InputStream input, String filename, DraftOptions options, String flowId, SaveMode mode) {
        if (TransactionSynchronizationManager.isActualTransactionActive()) {
            throw new IllegalStateException("对象发布编排不能加入外层事务");
        }
        Objects.requireNonNull(options, "options");
        if (filename == null || !filename.toLowerCase(Locale.ROOT).endsWith(".zip")) {
            throw new BizException(CommonErrorCode.PARAM_INVALID, "仅支持ZIP资产包");
        }
        String publisherId = publishers.publisherId(principal);
        // 先验证真实发布者，再检查草稿必填标签；无效输入不能创建暂存对象。
        List<String> draftTags = options instanceof DraftSaveOptions draft ? draft.normalizedTags() : null;
        var original = options.getAssetId() == null ? null : assets.getById(options.getAssetId());
        if (options.getAssetId() != null && original == null) throw new BizException(CommonErrorCode.NOT_FOUND);
        checkExisting(publisherId, original, options, mode);
        checkCategory(options.getCategoryId());
        if (mode == SaveMode.PUBLISH) review.prepare(flowId);
        String assetId = original == null ? UlidGenerator.next() : original.getAssetId();
        var staged = artifacts.stage(Objects.requireNonNull(input, "input"));
        String version = null;
        boolean[] completionBound = {false};
        try (var validated = validation.validate(staged, new PackageValidationContext(
                original == null ? null : original.getName(), original == null ? null : AssetType.fromCode(original.getAssetType()),
                null, null, null, publisherId))) {
            var metadata = validated.result();
            var tags = draftTags == null ? metadata.tags() : draftTags;
            version = metadata.version();
            checkMetadata(metadata);
            conflicts.requireAvailable(original, metadata);
            String key = artifacts.promote(staged, assetId, version);
            for (var file : metadata.files()) {
                if (file.isIcon()) try (var icon = validated.openFile(file.path())) {
                    artifacts.uploadIcon(staged, assetId, version, icon, file.fileSize(), file.fileSha256());
                }
            }
            // 所有网络对象写入先完成，再开启短数据库事务。
            var transaction = new TransactionTemplate(transactions);
            transaction.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
            return Objects.requireNonNull(transaction.execute(status -> {
                if (original == null) {
                    // 先锁全局标识，再执行事务内首个业务查询；回调在事务完成后才释放。
                    String identifierKey = identifierLockKey(metadata.name());
                    reviewLocks.unlockAfterTransaction(identifierKey, lockIdentifier(identifierKey));
                }
                artifacts.bindPublication(staged, assetId, metadata.version());
                completionBound[0] = true;
                return persist(principal, publisherId, original, assetId, key, options, metadata, tags, flowId, mode);
            }));
        } catch (DuplicateKeyException conflict) {
            // 对象和数据都不可覆盖；唯一键冲突后按事务回调清理本次对象。
            if (original == null) throw AssetPublicationConflictChecker.identifierConflict();
            throw new BizException(CommonErrorCode.VERSION_EXISTS);
        } catch (IOException failure) {
            throw new BizException(CommonErrorCode.SERVICE_UNAVAILABLE, "包内文件暂时无法读取");
        } finally {
            // 一旦绑定事务回调，仅由完成状态决定补偿；UNKNOWN不能被异常分支误删。
            if (!completionBound[0]) {
                if (version == null) artifacts.cleanTemp(staged.uploadId());
                else artifacts.rollback(staged, assetId, version);
            }
        }
    }

    /** 从已校验包名或持久化标识生成跨发布者共用的写锁 key。 */
    private String identifierLockKey(String name) {
        return RedisKeyConstants.LOCK_ASSET_IDENTIFIER_PREFIX + name.toLowerCase(Locale.ROOT);
    }

    /** 同一标识正在写入时拒绝竞争请求，由调用方稍后重试。 */
    private String lockIdentifier(String key) {
        return reviewLocks.lockOrThrow(key, "资产标识正在处理中，请稍后重试");
    }

    /** 锁内重查归属、生命周期、全局标识和版本冲突，再原子写入资产与审核记录。 */
    private SavedPackage persist(ArtifactPrincipal principal, String publisherId, MarketAssets original, String assetId, String key,
            DraftOptions options, PackageValidationResult metadata, List<String> tags, String flowId, SaveMode mode) {
        // 与流程配置修改使用同一公共锁，事务完成前不释放；草稿保存不触碰审核锁。
        String lock = mode == SaveMode.PUBLISH ? reviewLocks.lockOrThrow(RedisKeyConstants.LOCK_REVIEW_WRITE) : null;
        try {
            // 对象上传期间可能发生账号停用或权限变化，落库前再次核对当前权限及归属。
            if (!publisherId.equals(publishers.publisherId(principal))) throw new BizException(CommonErrorCode.CONFLICT, "发布者身份已变化，请重试");
            var now = LocalDateTime.now(TimeConstants.ZONE);
            var current = original == null ? null : assets.findForUpdate(assetId);
            if (original != null && current == null) throw new BizException(CommonErrorCode.NOT_FOUND);
            checkExisting(publisherId, current, options, mode);
            checkCategory(options.getCategoryId());
            conflicts.requireAvailable(current, metadata);
            var plan = mode == SaveMode.PUBLISH ? review.prepare(flowId) : null;
            if (current == null) {
                current = MarketAssets.builder().assetId(assetId).assetType(metadata.assetType().getCode()).storageMode(StorageMode.UPLOAD.getCode())
                        .name(metadata.name()).displayName(metadata.displayName()).description(metadata.description()).publisherId(publisherId)
                        .categoryId(options.getCategoryId()).tags(String.join(",", tags))
                        .visibility(Objects.requireNonNullElse(options.getVisibility(), Visibility.PUBLIC).getCode())
                        .lifecycle(Lifecycle.DRAFT.getCode()).createTime(now).updateBy(publisherId).updateTime(now).build();
                saved(assets.save(current));
            } else if (!current.getName().equals(metadata.name()) || !current.getAssetType().equals(metadata.assetType().getCode())) {
                throw new BizException(CommonErrorCode.PARAM_INVALID, "包名或资产类型已变化，请重新上传");
            }
            if (mode == SaveMode.DRAFT && original != null && Lifecycle.DRAFT.getCode().equals(current.getLifecycle())) {
                // 复用现有资产级tags列；只更新未上架资产，并与版本/文件在同一事务提交或回滚。
                saved(assets.update(Wrappers.<MarketAssets>lambdaUpdate().eq(MarketAssets::getAssetId, assetId)
                        .set(MarketAssets::getTags, String.join(",", tags))
                        .set(MarketAssets::getUpdateBy, publisherId).set(MarketAssets::getUpdateTime, now)));
            }
            // 已发布资产的展示快照和旧版本不改动，发布接口仍使用包内标签。
            saveTags(tags, publisherId, now);
            String versionId = UlidGenerator.next(), reviewId = mode == SaveMode.PUBLISH ? UlidGenerator.next() : null;
            saved(versions.save(MarketAssetVersions.builder().versionId(versionId).assetId(assetId).version(metadata.version())
                    .changelog(options.getChangelog()).filePath(key).fileSize(metadata.fileSize()).artifactSha256(metadata.artifactSha256())
                    .moderationStatus((mode == SaveMode.DRAFT ? ModerationStatus.DRAFT : ModerationStatus.PENDING).getCode())
                    .publishResult(PublishResult.PENDING.getCode()).reviewRecordId(reviewId)
                    .createdBy(publisherId).createTime(now).updateBy(publisherId).updateTime(now).build()));
            var rows = metadata.files().stream().map(file -> MarketAssetFiles.builder().fileId(UlidGenerator.next()).versionId(versionId)
                    .path(file.path()).fileSize(Long.toString(file.fileSize())).fileSha256(file.fileSha256()).contentType(file.contentType())
                    .isIcon(file.isIcon() ? 1 : 0).createTime(now).build()).toList();
            saved(files.saveBatch(rows, 100));
            if (mode == SaveMode.PUBLISH) {
                review.enqueue(reviewId, assetId, versionId, publisherId, plan, now);
                events.publishEvent(new AssetPublicationSubmittedEvent(assetId, versionId, reviewId, publisherId,
                        metadata.name(), metadata.displayName(), metadata.version()));
                // 复用既有提交后索引监听；草稿不触发索引、扫描或送审通知。
                events.publishEvent(new AssetIndexChangedEvent(List.of(assetId)));
            }
            return new SavedPackage(assetId, versionId, reviewId, metadata);
        } finally {
            reviewLocks.unlockAfterTransaction(RedisKeyConstants.LOCK_REVIEW_WRITE, lock);
        }
    }

    /** 已发布资产更新直接送审；只有新建且从未送审的上传资产可以继续保存或提交草稿。 */
    private void checkExisting(String publisherId, MarketAssets asset, DraftOptions options, SaveMode mode) {
        if (asset == null) return;
        if (!publisherId.equals(asset.getPublisherId())) throw new BizException(CommonErrorCode.NOT_FOUND);
        boolean allowedLifecycle = (mode == SaveMode.DRAFT ? Lifecycle.DRAFT : Lifecycle.PUBLISHED).getCode().equals(asset.getLifecycle());
        if (!allowedLifecycle || !StorageMode.UPLOAD.getCode().equals(asset.getStorageMode())) {
            throw new BizException(CommonErrorCode.CONFLICT, mode == SaveMode.DRAFT
                    ? "草稿仅支持新建资产，已有资产更新请直接提交审核" : "仅支持为已发布的上传资产追加版本；已有草稿请传versionId提交");
        }
        if ((options.getVisibility() != null && !options.getVisibility().getCode().equals(asset.getVisibility()))
                || (options.getCategoryId() != null && !options.getCategoryId().equals(asset.getCategoryId()))) {
            throw new BizException(CommonErrorCode.PARAM_INVALID, "追加版本不能修改分类或可见性");
        }
        if (mode == SaveMode.DRAFT && versions.count(Wrappers.<MarketAssetVersions>lambdaQuery()
                .eq(MarketAssetVersions::getAssetId, asset.getAssetId()).and(query -> query
                        .ne(MarketAssetVersions::getModerationStatus, ModerationStatus.DRAFT.getCode())
                        .or().ne(MarketAssetVersions::getPublishResult, PublishResult.PENDING.getCode())
                        .or().isNotNull(MarketAssetVersions::getReviewRecordId))) > 0) {
            throw new BizException(CommonErrorCode.CONFLICT, "资产已提交审核，不能继续保存或重复提交草稿");
        }
    }

    /** 仅允许真实分类，dimension为空的标签记录不能用作分类。 */
    private void checkCategory(String id) {
        if (id == null) return;
        var category = categories.getById(id);
        if (category == null || !StringCodeEnums.isValidCode(CategoryDimension.class, category.getDimension())) {
            throw new BizException(CommonErrorCode.PARAM_INVALID, "分类不存在或不是分类记录");
        }
    }

    /** 对齐现有DDL字符及TEXT字节上限，不在数据库写入时静默截断。 */
    private void checkMetadata(PackageValidationResult metadata) {
        if (metadata.name().length() > 128 || metadata.version().length() > 50 || metadata.displayName().length() > 255
                || metadata.description().getBytes(StandardCharsets.UTF_8).length > 65535
                || String.join(",", metadata.tags()).getBytes(StandardCharsets.UTF_8).length > 65535
                || metadata.tags().stream().anyMatch(tag -> tag.length() > 64 || tag.contains(",") || tag.contains("，"))
                || metadata.files().stream().anyMatch(file -> file.path().length() > 512)) {
            throw new BizException(CommonErrorCode.BUSINESS_ERROR, "包元数据超出数据库字段限制");
        }
    }

    /** 标签沿用已有分类/标签模型登记，不引入新表或跨模块写入。 */
    private void saveTags(List<String> tags, String publisherId, LocalDateTime now) {
        for (String tag : tags) {
            if (categories.count(Wrappers.<MarketCategories>lambdaQuery().isNull(MarketCategories::getDimension).eq(MarketCategories::getName, tag)) == 0) {
                saved(categories.save(MarketCategories.builder().categoryId(UlidGenerator.next()).name(tag).createdBy(publisherId)
                        .createTime(now).updateBy(publisherId).updateTime(now).build()));
            }
        }
    }

    /** 表级写入返回false时中止整个发布事务。 */
    private void saved(boolean value) {
        if (!value) throw new BizException(CommonErrorCode.INTERNAL_ERROR, "发布数据保存失败");
    }

    /** 仅区分是否送审，不允许调用方传入任意状态。 */
    private enum SaveMode { DRAFT, PUBLISH }

    /** 事务内保存结果；由入口映射成各自的响应，不向外暴露存储路径和内部审核计划。 */
    private record SavedPackage(String assetId, String versionId, String reviewRecordId, PackageValidationResult metadata) { }
}
