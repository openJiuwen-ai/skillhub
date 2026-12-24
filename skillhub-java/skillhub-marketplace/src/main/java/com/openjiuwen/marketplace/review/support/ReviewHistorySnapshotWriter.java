package com.openjiuwen.marketplace.review.support;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.toolkit.IdWorker;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.openjiuwen.marketplace.entity.MarketReviewHistorySnapshots;
import com.openjiuwen.marketplace.entity.MarketReviewRecords;
import com.openjiuwen.marketplace.review.model.response.ReviewDetailView;
import com.openjiuwen.marketplace.service.MarketReviewHistorySnapshotsService;
import com.openjiuwen.common.constant.TimeConstants;
import com.openjiuwen.common.data.entity.MarketAssetVersions;
import com.openjiuwen.common.data.entity.MarketAssets;
import com.openjiuwen.common.data.entity.Users;
import com.openjiuwen.common.data.service.MarketAssetVersionsService;
import com.openjiuwen.common.data.service.MarketAssetsService;
import com.openjiuwen.common.data.service.UsersService;
import com.openjiuwen.common.error.BizException;
import com.openjiuwen.common.error.CommonErrorCode;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

import java.time.LocalDateTime;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;

/**
 * 审核通过/驳回后的历史快照写入器。
 *
 * <p>必须在人工审核决策的同一事务中调用，保证审核状态更新与快照写入原子成功。
 */
@Component
public class ReviewHistorySnapshotWriter {

    private static final Logger log = LoggerFactory.getLogger(ReviewHistorySnapshotWriter.class);

    private final MarketReviewHistorySnapshotsService snapshotService;
    private final MarketAssetsService assetsService;
    private final MarketAssetVersionsService versionsService;
    private final UsersService usersService;
    private final ReviewDetailAssembler detailAssembler;
    private final ObjectMapper objectMapper;

    /**
     * 构造快照写入器。
     *
     * @param snapshotService 快照表服务
     * @param assetsService   资产服务
     * @param versionsService 版本服务
     * @param usersService    用户服务
     * @param detailAssembler 审核详情组装器
     * @param objectMapper    JSON 序列化器
     */
    public ReviewHistorySnapshotWriter(MarketReviewHistorySnapshotsService snapshotService,
                                       MarketAssetsService assetsService,
                                       MarketAssetVersionsService versionsService,
                                       UsersService usersService,
                                       ReviewDetailAssembler detailAssembler,
                                       ObjectMapper objectMapper) {
        this.snapshotService = snapshotService;
        this.assetsService = assetsService;
        this.versionsService = versionsService;
        this.usersService = usersService;
        this.detailAssembler = detailAssembler;
        this.objectMapper = objectMapper;
    }

    /**
     * 生成并保存审核历史快照；已存在同一审核记录的快照时直接返回已有快照。
     *
     * @param review 已更新状态与审核结论的审核记录
     * @return 审核历史快照
     */
    public MarketReviewHistorySnapshots write(MarketReviewRecords review) {
        MarketReviewHistorySnapshots existing = snapshotService.getOne(
                new LambdaQueryWrapper<MarketReviewHistorySnapshots>()
                        .eq(MarketReviewHistorySnapshots::getReviewRecordId, review.getReviewRecordId()));
        if (existing != null) {
            return existing;
        }
        MarketAssets asset = review.getAssetId() == null ? null : assetsService.getById(review.getAssetId());
        MarketAssetVersions version = review.getVersionId() == null ? null
                : versionsService.getById(review.getVersionId());
        if (asset == null || version == null) {
            throw new BizException(CommonErrorCode.BUSINESS_ERROR, "审核记录关联的资产或版本不存在，无法生成历史快照");
        }
        Set<String> userIds = new HashSet<>();
        if (asset.getPublisherId() != null) {
            userIds.add(asset.getPublisherId());
        }
        if (review.getReviewerId() != null) {
            userIds.add(review.getReviewerId());
        }
        Map<String, String> userNames = new HashMap<>();
        if (!userIds.isEmpty()) {
            for (Users user : usersService.listByIds(userIds)) {
                if (user.getUserId() != null) {
                    userNames.put(user.getUserId(), user.getName());
                }
            }
        }
        ReviewDetailView detail = detailAssembler.assemble(review);
        String detailJson;
        try {
            detailJson = objectMapper.writeValueAsString(detail);
        } catch (JsonProcessingException ex) {
            throw new BizException(CommonErrorCode.INTERNAL_ERROR, "审核历史快照序列化失败");
        }
        LocalDateTime now = LocalDateTime.now(TimeConstants.ZONE);
        MarketReviewHistorySnapshots snapshot = MarketReviewHistorySnapshots.builder()
                .snapshotId(IdWorker.getIdStr())
                .reviewRecordId(review.getReviewRecordId())
                .assetId(asset.getAssetId())
                .assetName(asset.getDisplayName())
                .assetType(asset.getAssetType())
                .version(version.getVersion())
                .flowId(review.getFlowId())
                .flowName(review.getFlowName())
                .publisherName(userNames.getOrDefault(asset.getPublisherId(), ""))
                .reviewerName(review.getReviewerId() == null ? null : userNames.get(review.getReviewerId()))
                .status(review.getStatus())
                .reviewedAt(review.getReviewedAt())
                .rejectReason(review.getRejectReason())
                .submitTime(review.getCreateTime())
                .updateTime(review.getUpdateTime())
                .detailJson(detailJson)
                .snapshotTime(now)
                .build();
        snapshotService.save(snapshot);
        log.info("审核历史快照已保存 reviewRecordId={}, snapshotId={}, status={}",
                review.getReviewRecordId(), snapshot.getSnapshotId(), review.getStatus());
        return snapshot;
    }
}
