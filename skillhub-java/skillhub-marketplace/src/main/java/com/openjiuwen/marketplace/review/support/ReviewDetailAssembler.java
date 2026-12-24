package com.openjiuwen.marketplace.review.support;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.openjiuwen.marketplace.entity.MarketAssetScans;
import com.openjiuwen.marketplace.entity.MarketReviewFlows;
import com.openjiuwen.marketplace.entity.MarketReviewRecords;
import com.openjiuwen.marketplace.entity.MarketScanEndpoints;
import com.openjiuwen.marketplace.review.model.response.ReviewDetailView;
import com.openjiuwen.marketplace.review.model.response.ReviewScanView;
import com.openjiuwen.marketplace.service.MarketAssetScansService;
import com.openjiuwen.marketplace.service.MarketReviewFlowsService;
import com.openjiuwen.marketplace.service.MarketScanEndpointsService;
import com.openjiuwen.common.data.entity.MarketAssetVersions;
import com.openjiuwen.common.data.entity.MarketAssets;
import com.openjiuwen.common.data.entity.Users;
import com.openjiuwen.common.data.service.MarketAssetVersionsService;
import com.openjiuwen.common.data.service.MarketAssetsService;
import com.openjiuwen.common.data.service.UsersService;
import com.openjiuwen.common.enums.ReviewStatus;
import com.openjiuwen.common.enums.ScanStatus;
import com.openjiuwen.common.enums.StringCodeEnums;
import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * 审核详情组装器：按当前数据组装精简后的审核详情，供实时查询和历史快照写入复用。
 */
@Component
public class ReviewDetailAssembler {

    private final MarketAssetsService assetsService;
    private final MarketAssetVersionsService versionsService;
    private final MarketReviewFlowsService reviewFlowsService;
    private final MarketScanEndpointsService scanEndpointsService;
    private final MarketAssetScansService assetScansService;
    private final UsersService usersService;

    /**
     * 构造审核详情组装器。
     *
     * @param assetsService        资产服务
     * @param versionsService      版本服务
     * @param reviewFlowsService   审核流程节点服务
     * @param scanEndpointsService 扫描服务配置服务
     * @param assetScansService    扫描记录服务
     * @param usersService         用户服务
     */
    public ReviewDetailAssembler(MarketAssetsService assetsService,
                                 MarketAssetVersionsService versionsService,
                                 MarketReviewFlowsService reviewFlowsService,
                                 MarketScanEndpointsService scanEndpointsService,
                                 MarketAssetScansService assetScansService,
                                 UsersService usersService) {
        this.assetsService = assetsService;
        this.versionsService = versionsService;
        this.reviewFlowsService = reviewFlowsService;
        this.scanEndpointsService = scanEndpointsService;
        this.assetScansService = assetScansService;
        this.usersService = usersService;
    }

    /**
     * 按当前源数据组装审核详情。
     *
     * @param record 审核记录
     * @return 审核详情
     */
    public ReviewDetailView assemble(MarketReviewRecords record) {
        MarketAssets asset = record.getAssetId() == null ? null : assetsService.getById(record.getAssetId());
        MarketAssetVersions version = record.getVersionId() == null ? null
                : versionsService.getById(record.getVersionId());
        List<MarketReviewFlows> flowRows = listFlowNodes(record.getFlowId());
        Map<String, Integer> endpointOrder = new HashMap<>();
        for (int i = 0; i < flowRows.size(); i++) {
            MarketReviewFlows row = flowRows.get(i);
            if (row.getEndpointId() != null) {
                endpointOrder.putIfAbsent(row.getEndpointId(), i);
            }
        }
        List<MarketAssetScans> scans = listScans(record.getReviewRecordId());
        scans.sort(Comparator
                .comparing((MarketAssetScans scan) -> scan.getEndpointId() == null ? 0 : 1)
                .thenComparing(scan -> scan.getEndpointId() == null ? -1
                        : endpointOrder.getOrDefault(scan.getEndpointId(), Integer.MAX_VALUE))
                .thenComparing(MarketAssetScans::getCreateTime,
                        Comparator.nullsLast(Comparator.naturalOrder()))
                .thenComparing(MarketAssetScans::getScanId,
                        Comparator.nullsLast(Comparator.naturalOrder())));
        Set<String> endpointIds = new HashSet<>();
        for (MarketReviewFlows row : flowRows) {
            if (row.getEndpointId() != null) {
                endpointIds.add(row.getEndpointId());
            }
        }
        for (MarketAssetScans scan : scans) {
            if (scan.getEndpointId() != null) {
                endpointIds.add(scan.getEndpointId());
            }
        }
        Map<String, MarketScanEndpoints> endpoints = new HashMap<>();
        if (!endpointIds.isEmpty()) {
            for (MarketScanEndpoints endpoint : scanEndpointsService.listByIds(endpointIds)) {
                endpoints.put(endpoint.getEndpointId(), endpoint);
            }
        }
        Set<String> userIds = new HashSet<>();
        if (asset != null && asset.getPublisherId() != null) {
            userIds.add(asset.getPublisherId());
        }
        if (record.getReviewerId() != null) {
            userIds.add(record.getReviewerId());
        }
        Map<String, String> userNames = new HashMap<>();
        if (!userIds.isEmpty()) {
            for (Users user : usersService.listByIds(userIds)) {
                if (user.getUserId() != null) {
                    userNames.put(user.getUserId(), user.getName());
                }
            }
        }
        List<ReviewDetailView.FlowNodeView> flowNodes = flowRows.stream()
                .map(row -> {
                    MarketScanEndpoints endpoint = endpoints.get(row.getEndpointId());
                    return new ReviewDetailView.FlowNodeView(
                            row.getFlowStepId(),
                            row.getEndpointId(),
                            endpoint == null ? null : endpoint.getName(),
                            row.getSortNo() == null ? 0 : row.getSortNo(),
                            Integer.valueOf(1).equals(row.getEnabled()),
                            !Integer.valueOf(0).equals(row.getBlockOnFail()));
                })
                .toList();
        List<ReviewScanView> scanViews = scans.stream()
                .map(scan -> {
                    MarketScanEndpoints endpoint = endpoints.get(scan.getEndpointId());
                    return new ReviewScanView(
                            scan.getScanId(),
                            scan.getEndpointId(),
                            endpoint == null ? null : endpoint.getName(),
                            scan.getStatus(),
                            scan.getVerdict(),
                            scan.getError(),
                            scan.getStartedAt(),
                            scan.getFinishedAt());
                })
                .toList();
        ReviewStatus reviewStatus = StringCodeEnums.fromCodeOrNull(ReviewStatus.class, record.getStatus());
        String statusLabel = reviewStatus == null ? record.getStatus() : reviewStatus.getLabel();
        boolean builtInScanFailed = scans.stream().anyMatch(scan -> scan.getEndpointId() == null
                && ScanStatus.FAILED.getCode().equals(scan.getStatus()));
        return new ReviewDetailView(
                new ReviewDetailView.ReviewView(
                        record.getReviewRecordId(),
                        statusLabel,
                        record.getReviewerId() == null ? null : userNames.get(record.getReviewerId()),
                        record.getRejectReason(),
                        record.getReviewedAt(),
                        record.getFlowId(),
                        record.getFlowName(),
                        record.getCreateTime(),
                        record.getUpdateTime(),
                        builtInScanFailed),
                new ReviewDetailView.AssetView(
                        asset == null ? null : asset.getName(),
                        asset == null ? null : asset.getDisplayName(),
                        asset == null ? null : asset.getAssetType(),
                        asset == null || asset.getPublisherId() == null ? null
                                : userNames.get(asset.getPublisherId()),
                        asset == null ? null : asset.getVisibility(),
                        asset == null ? null : asset.getDescription()),
                new ReviewDetailView.VersionView(
                        version == null ? null : version.getVersion(),
                        version == null ? null : version.getChangelog(),
                        version == null ? null : version.getFileSize(),
                        version == null ? null : version.getModerationStatus(),
                        version == null ? null : version.getCreateTime()),
                flowNodes,
                scanViews);
    }

    /**
     * 查询流程节点列表，按排序号升序。
     *
     * @param flowId 流程 ID
     * @return 流程节点列表
     */
    private List<MarketReviewFlows> listFlowNodes(String flowId) {
        if (flowId == null || flowId.isBlank()) {
            return List.of();
        }
        return reviewFlowsService.list(new LambdaQueryWrapper<MarketReviewFlows>()
                .eq(MarketReviewFlows::getFlowId, flowId)
                .orderByAsc(MarketReviewFlows::getSortNo)
                .orderByAsc(MarketReviewFlows::getFlowStepId));
    }

    /**
     * 查询某次审核的扫描记录列表。
     *
     * @param reviewId 审核记录 ID
     * @return 扫描记录列表
     */
    private List<MarketAssetScans> listScans(String reviewId) {
        if (reviewId == null || reviewId.isBlank()) {
            return new ArrayList<>();
        }
        return new ArrayList<>(assetScansService.list(new LambdaQueryWrapper<MarketAssetScans>()
                .eq(MarketAssetScans::getRunId, reviewId)));
    }
}
