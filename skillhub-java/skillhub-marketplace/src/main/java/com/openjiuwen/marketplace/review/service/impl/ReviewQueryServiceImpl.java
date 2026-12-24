package com.openjiuwen.marketplace.review.service.impl;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.metadata.IPage;
import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.openjiuwen.marketplace.entity.MarketAssetScans;
import com.openjiuwen.marketplace.entity.MarketReviewHistorySnapshots;
import com.openjiuwen.marketplace.entity.MarketReviewRecords;
import com.openjiuwen.marketplace.entity.MarketScanEndpoints;
import com.openjiuwen.marketplace.review.model.response.ReviewDetailView;
import com.openjiuwen.marketplace.review.model.response.ReviewHistoryItemView;
import com.openjiuwen.marketplace.review.model.response.ReviewQueueItemView;
import com.openjiuwen.marketplace.review.model.internal.ReviewQueueRow;
import com.openjiuwen.marketplace.review.model.response.ScanDetailView;
import com.openjiuwen.marketplace.review.support.ReviewDetailAssembler;
import com.openjiuwen.marketplace.service.MarketAssetScansService;
import com.openjiuwen.marketplace.service.MarketReviewHistorySnapshotsService;
import com.openjiuwen.marketplace.service.MarketReviewRecordsService;
import com.openjiuwen.marketplace.service.MarketScanEndpointsService;
import com.openjiuwen.marketplace.review.service.ReviewQueryService;
import com.openjiuwen.common.enums.AssetType;
import com.openjiuwen.common.enums.ReviewStatus;
import com.openjiuwen.common.enums.ScanStatus;
import com.openjiuwen.common.enums.StringCodeEnums;
import com.openjiuwen.common.error.BizException;
import com.openjiuwen.common.error.CommonErrorCode;
import com.openjiuwen.common.result.PageResult;
import org.springframework.stereotype.Service;

import java.time.LocalDateTime;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/**
 * 审核工作台查询服务实现。
 */
@Service
public class ReviewQueryServiceImpl implements ReviewQueryService {

    private final MarketReviewRecordsService reviewRecordsService;
    private final MarketReviewHistorySnapshotsService historySnapshotsService;
    private final MarketAssetScansService assetScansService;
    private final MarketScanEndpointsService scanEndpointsService;
    private final ReviewDetailAssembler detailAssembler;
    private final ObjectMapper objectMapper;

    /**
     * 构造审核查询服务。
     *
     * @param reviewRecordsService    审核记录服务
     * @param historySnapshotsService 审核历史快照服务
     * @param assetScansService       扫描记录服务
     * @param scanEndpointsService    扫描服务配置服务
     * @param detailAssembler         审核详情组装器
     * @param objectMapper            JSON 序列化器
     */
    public ReviewQueryServiceImpl(MarketReviewRecordsService reviewRecordsService,
                                  MarketReviewHistorySnapshotsService historySnapshotsService,
                                  MarketAssetScansService assetScansService,
                                  MarketScanEndpointsService scanEndpointsService,
                                  ReviewDetailAssembler detailAssembler,
                                  ObjectMapper objectMapper) {
        this.reviewRecordsService = reviewRecordsService;
        this.historySnapshotsService = historySnapshotsService;
        this.assetScansService = assetScansService;
        this.scanEndpointsService = scanEndpointsService;
        this.detailAssembler = detailAssembler;
        this.objectMapper = objectMapper;
    }

    /**
     * 分页查询待审核队列（扫描中/待审核）。
     */
    @Override
    public PageResult<ReviewQueueItemView> listReviewQueue(long pageNum, long pageSize, String assetType,
                                                           String status, String assetName,
                                                           String publisherName,
                                                           LocalDateTime submitStartTime,
                                                           LocalDateTime submitEndTime) {
        long current = Math.max(pageNum, 1L);
        long size = Math.max(pageSize, 1L);
        String assetTypeFilter = parseAssetType(assetType);
        ReviewStatus reviewStatus = parseReviewStatus(status);
        if (reviewStatus != null && reviewStatus != ReviewStatus.SCANNING
                && reviewStatus != ReviewStatus.PENDING) {
            throw new BizException(CommonErrorCode.PARAM_INVALID, "待审核队列仅支持扫描中或待审核状态");
        }
        String statusFilter = reviewStatus == null ? null : reviewStatus.getCode();
        String assetNameFilter = trimToNull(assetName);
        String publisherFilter = trimToNull(publisherName);
        validateTimeRange(submitStartTime, submitEndTime, "提交结束时间不能早于开始时间");
        IPage<ReviewQueueRow> page = reviewRecordsService.selectReviewQueuePage(
                new Page<>(current, size), assetTypeFilter, statusFilter, assetNameFilter,
                publisherFilter, submitStartTime, submitEndTime);
        List<ReviewQueueRow> rows = page.getRecords();
        List<String> reviewIds = rows.stream().map(ReviewQueueRow::getReviewRecordId).toList();
        Set<String> builtInScanFailedIds = new HashSet<>();
        if (!reviewIds.isEmpty()) {
            for (MarketAssetScans scan : assetScansService.list(
                    new LambdaQueryWrapper<MarketAssetScans>()
                            .in(MarketAssetScans::getRunId, reviewIds)
                            .isNull(MarketAssetScans::getEndpointId)
                            .eq(MarketAssetScans::getStatus, ScanStatus.FAILED.getCode()))) {
                builtInScanFailedIds.add(scan.getRunId());
            }
        }
        List<ReviewQueueItemView> items = rows.stream()
                .map(row -> new ReviewQueueItemView(
                        row.getReviewRecordId(),
                        row.getAssetId(),
                        row.getAssetName(),
                        row.getVersion(),
                        row.getPublisherName(),
                        row.getCreateTime(),
                        row.getUpdateTime(),
                        reviewStatusLabel(row.getStatus()),
                        builtInScanFailedIds.contains(row.getReviewRecordId())))
                .toList();
        return PageResult.of(items, page.getTotal(), current, size);
    }

    /**
     * 分页查询审核历史（通过/驳回），数据来自快照表。
     */
    @Override
    public PageResult<ReviewHistoryItemView> listReviewHistory(long pageNum, long pageSize, String assetType,
                                                              String status, String assetName, String publisherName,
                                                              String reviewerName,
                                                              LocalDateTime submitStartTime,
                                                              LocalDateTime submitEndTime,
                                                              LocalDateTime reviewedStartTime,
                                                              LocalDateTime reviewedEndTime) {
        long current = Math.max(pageNum, 1L);
        long size = Math.max(pageSize, 1L);
        String assetTypeFilter = parseAssetType(assetType);
        ReviewStatus reviewStatus = parseReviewStatus(status);
        if (reviewStatus != null && reviewStatus != ReviewStatus.APPROVED
                && reviewStatus != ReviewStatus.REJECTED) {
            throw new BizException(CommonErrorCode.PARAM_INVALID, "审核历史仅支持通过或驳回状态");
        }
        String statusFilter = reviewStatus == null ? null : reviewStatus.getCode();
        String assetNameFilter = trimToNull(assetName);
        String publisherFilter = trimToNull(publisherName);
        String reviewerFilter = trimToNull(reviewerName);
        validateTimeRange(submitStartTime, submitEndTime, "提交结束时间不能早于开始时间");
        validateTimeRange(reviewedStartTime, reviewedEndTime, "审结结束时间不能早于开始时间");
        IPage<MarketReviewHistorySnapshots> page = historySnapshotsService.selectHistoryPage(
                new Page<>(current, size), assetTypeFilter, statusFilter, assetNameFilter,
                publisherFilter, reviewerFilter,
                submitStartTime, submitEndTime, reviewedStartTime, reviewedEndTime);
        List<ReviewHistoryItemView> items = page.getRecords().stream()
                .map(row -> new ReviewHistoryItemView(
                        row.getReviewRecordId(),
                        row.getAssetId(),
                        row.getAssetName(),
                        row.getAssetType(),
                        row.getVersion(),
                        row.getFlowId(),
                        row.getFlowName(),
                        row.getPublisherName(),
                        row.getReviewerName(),
                        reviewStatusLabel(row.getStatus()),
                        row.getReviewedAt(),
                        row.getRejectReason(),
                        row.getSubmitTime(),
                        row.getUpdateTime()))
                .toList();
        return PageResult.of(items, page.getTotal(), current, size);
    }

    /**
     * 查询审核详情：已审结优先读取历史快照，否则实时组装。
     */
    @Override
    public ReviewDetailView getReviewDetail(String reviewRecordId) {
        String id = requireText(reviewRecordId, "请选择审核记录");
        MarketReviewRecords record = reviewRecordsService.getById(id);
        if (record == null) {
            throw new BizException(CommonErrorCode.NOT_FOUND, "审核记录不存在");
        }
        ReviewStatus status = StringCodeEnums.fromCodeOrNull(ReviewStatus.class, record.getStatus());
        if (status == ReviewStatus.APPROVED || status == ReviewStatus.REJECTED) {
            MarketReviewHistorySnapshots snapshot = historySnapshotsService.getOne(
                    new LambdaQueryWrapper<MarketReviewHistorySnapshots>()
                            .eq(MarketReviewHistorySnapshots::getReviewRecordId, id));
            if (snapshot == null || snapshot.getDetailJson() == null
                    || snapshot.getDetailJson().isBlank()) {
                throw new BizException(CommonErrorCode.NOT_FOUND,
                        "审核历史快照不存在，无法追溯该审核记录");
            }
            try {
                return objectMapper.readValue(snapshot.getDetailJson(), ReviewDetailView.class);
            } catch (JsonProcessingException ex) {
                throw new BizException(CommonErrorCode.INTERNAL_ERROR,
                        "审核历史快照内容异常，无法追溯该审核记录");
            }
        }
        return detailAssembler.assemble(record);
    }

    /**
     * 查询扫描详情。
     */
    @Override
    public ScanDetailView getScanDetail(String scanId) {
        String id = requireText(scanId, "请选择扫描记录");
        MarketAssetScans scan = assetScansService.getById(id);
        if (scan == null) {
            throw new BizException(CommonErrorCode.NOT_FOUND, "扫描记录不存在");
        }
        MarketScanEndpoints endpoint = scan.getEndpointId() == null ? null
                : scanEndpointsService.getById(scan.getEndpointId());
        return new ScanDetailView(
                scan.getScanId(),
                scan.getRunId(),
                endpoint == null ? null : endpoint.getName(),
                endpoint == null ? null : endpoint.getMethod(),
                endpoint == null ? null : endpoint.getUrl(),
                endpoint == null || endpoint.getTimeoutSec() == null ? 0 : endpoint.getTimeoutSec(),
                endpoint == null || endpoint.getRetryTimes() == null ? 0 : endpoint.getRetryTimes(),
                scan.getStatus(),
                scan.getVerdict(),
                scan.getError(),
                scan.getStartedAt(),
                scan.getFinishedAt(),
                scan.getCreateTime());
    }

    /**
     * 解析资产类型筛选条件。
     *
     * @param assetType 原始资产类型
     * @return 规范化后的资产类型，未传返回 null
     */
    private String parseAssetType(String assetType) {
        String value = trimToNull(assetType);
        if (value == null) {
            return null;
        }
        AssetType type = StringCodeEnums.fromCodeOrNull(AssetType.class, value);
        if (type == null) {
            throw new BizException(CommonErrorCode.PARAM_INVALID, "资产类型不正确");
        }
        return type.getCode();
    }

    /**
     * 解析审核状态筛选条件，支持编码或中文展示名。
     *
     * @param status 原始审核状态
     * @return 审核状态枚举，未传返回 null
     */
    private ReviewStatus parseReviewStatus(String status) {
        String value = trimToNull(status);
        if (value == null) {
            return null;
        }
        ReviewStatus reviewStatus = StringCodeEnums.fromCodeOrNull(ReviewStatus.class, value);
        if (reviewStatus == null) {
            for (ReviewStatus candidate : ReviewStatus.values()) {
                if (candidate.getLabel().equals(value)) {
                    reviewStatus = candidate;
                    break;
                }
            }
        }
        if (reviewStatus == null) {
            throw new BizException(CommonErrorCode.PARAM_INVALID, "审核状态不正确");
        }
        return reviewStatus;
    }

    /**
     * 审核状态编码转中文展示名。
     *
     * @param status 审核状态编码
     * @return 中文展示名，未知编码原样返回
     */
    private String reviewStatusLabel(String status) {
        ReviewStatus reviewStatus = StringCodeEnums.fromCodeOrNull(ReviewStatus.class, status);
        return reviewStatus == null ? status : reviewStatus.getLabel();
    }

    /**
     * 校验时间区间。
     *
     * @param start   开始时间
     * @param end     结束时间
     * @param message 错误提示
     */
    private void validateTimeRange(LocalDateTime start, LocalDateTime end, String message) {
        if (start != null && end != null && end.isBefore(start)) {
            throw new BizException(CommonErrorCode.PARAM_INVALID, message);
        }
    }

    /**
     * 校验字符串非空并返回去除首尾空白后的结果。
     *
     * @param value   原始值
     * @param message 校验失败提示
     * @return 去空白后的值
     */
    private String requireText(String value, String message) {
        if (value == null || value.isBlank()) {
            throw new BizException(CommonErrorCode.PARAM_INVALID, message);
        }
        return value.trim();
    }

    /**
     * 空白字符串转为 null。
     *
     * @param value 原始值
     * @return 去空白后的值或 null
     */
    private String trimToNull(String value) {
        return value == null || value.isBlank() ? null : value.trim();
    }
}
