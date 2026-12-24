package com.openjiuwen.marketplace.service;

import com.baomidou.mybatisplus.core.metadata.IPage;
import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import com.baomidou.mybatisplus.extension.service.IService;
import com.openjiuwen.marketplace.entity.MarketReviewHistorySnapshots;

import java.time.LocalDateTime;

/**
 * 审核历史快照表级服务接口。
 */
public interface MarketReviewHistorySnapshotsService extends IService<MarketReviewHistorySnapshots> {

    /**
     * 分页查询审核历史快照，不加载详情 JSON。
     *
     * @param page              分页参数
     * @param assetType         资产类型编码，可为空
     * @param status            审核结果编码，可为空
     * @param assetName         资产显示名称关键字，可为空
     * @param publisherName     发布人名称关键字，可为空
     * @param reviewerName      审核人名称关键字，可为空
     * @param submitStartTime   提交开始时间，可为空
     * @param submitEndTime     提交结束时间，可为空
     * @param reviewedStartTime 审结开始时间，可为空
     * @param reviewedEndTime   审结结束时间，可为空
     * @return 审核历史快照分页结果
     */
    IPage<MarketReviewHistorySnapshots> selectHistoryPage(Page<MarketReviewHistorySnapshots> page,
                                                          String assetType, String status, String assetName,
                                                          String publisherName, String reviewerName,
                                                          LocalDateTime submitStartTime, LocalDateTime submitEndTime,
                                                          LocalDateTime reviewedStartTime,
                                                          LocalDateTime reviewedEndTime);
}
