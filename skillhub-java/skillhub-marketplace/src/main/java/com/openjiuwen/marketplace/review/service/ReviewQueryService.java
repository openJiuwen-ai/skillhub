package com.openjiuwen.marketplace.review.service;

import com.openjiuwen.marketplace.review.model.response.ReviewDetailView;
import com.openjiuwen.marketplace.review.model.response.ReviewHistoryItemView;
import com.openjiuwen.marketplace.review.model.response.ReviewQueueItemView;
import com.openjiuwen.marketplace.review.model.response.ScanDetailView;
import com.openjiuwen.common.result.PageResult;

import java.time.LocalDateTime;

/**
 * 审核工作台查询服务：待审核队列、审核历史、审核详情与扫描详情。
 */
public interface ReviewQueryService {

    /**
     * 分页查询待审核队列（扫描中/待审核），可按资产名称、发布人、提交时间、资产类型与审核状态筛选。
     *
     * @param pageNum         页码
     * @param pageSize        每页条数
     * @param assetType       资产类型，可为空
     * @param status          审核状态，可为空，仅允许扫描中/待审核
     * @param assetName       资产名称模糊搜索关键字，可为空
     * @param publisherName   发布人模糊搜索关键字，可为空
     * @param submitStartTime 提交开始时间，可为空
     * @param submitEndTime   提交结束时间，可为空
     * @return 待审核队列分页结果
     */
    PageResult<ReviewQueueItemView> listReviewQueue(long pageNum, long pageSize, String assetType,
                                                    String status, String assetName, String publisherName,
                                                    LocalDateTime submitStartTime,
                                                    LocalDateTime submitEndTime);

    /**
     * 分页查询审核历史（通过/驳回），数据全部来自审核历史快照表。
     *
     * @param pageNum           页码
     * @param pageSize          每页条数
     * @param assetType         资产类型，可为空
     * @param status            审核结果，可为空，仅允许通过/驳回
     * @param assetName         资产显示名称关键字，可为空
     * @param publisherName     发布人名称关键字，可为空
     * @param reviewerName      审核人名称关键字，可为空
     * @param submitStartTime   提交开始时间，可为空
     * @param submitEndTime     提交结束时间，可为空
     * @param reviewedStartTime 审结开始时间，可为空
     * @param reviewedEndTime   审结结束时间，可为空
     * @return 审核历史分页结果
     */
    PageResult<ReviewHistoryItemView> listReviewHistory(long pageNum, long pageSize, String assetType,
                                                       String status, String assetName, String publisherName,
                                                       String reviewerName,
                                                       LocalDateTime submitStartTime, LocalDateTime submitEndTime,
                                                       LocalDateTime reviewedStartTime,
                                                       LocalDateTime reviewedEndTime);

    /**
     * 查询审核详情：审核中实时查询，已通过/驳回优先读取历史快照。
     *
     * @param reviewRecordId 审核记录 ID
     * @return 审核详情
     */
    ReviewDetailView getReviewDetail(String reviewRecordId);

    /**
     * 查询扫描详情。
     *
     * @param scanId 扫描记录 ID
     * @return 扫描详情
     */
    ScanDetailView getScanDetail(String scanId);
}
