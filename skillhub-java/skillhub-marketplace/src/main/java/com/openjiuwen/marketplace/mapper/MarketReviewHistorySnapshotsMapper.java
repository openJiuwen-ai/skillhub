package com.openjiuwen.marketplace.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.baomidou.mybatisplus.core.metadata.IPage;
import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import com.openjiuwen.marketplace.entity.MarketReviewHistorySnapshots;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;

import java.time.LocalDateTime;

/**
 * 审核历史快照 Mapper。
 */
@Mapper
public interface MarketReviewHistorySnapshotsMapper extends BaseMapper<MarketReviewHistorySnapshots> {

    /**
     * 分页查询审核历史快照，返回列表字段，不查询 detail_json。
     *
     * @param page             分页参数
     * @param assetType        资产类型编码，可为空
     * @param status           审核结果编码，可为空
     * @param assetName        资产显示名称关键字，可为空
     * @param publisherName    发布人名称关键字，可为空
     * @param reviewerName     审核人名称关键字，可为空
     * @param submitStartTime  提交开始时间，可为空
     * @param submitEndTime    提交结束时间，可为空
     * @param reviewedStartTime 审结开始时间，可为空
     * @param reviewedEndTime  审结结束时间，可为空
     * @return 审核历史快照分页结果
     */
    IPage<MarketReviewHistorySnapshots> selectHistoryPage(Page<MarketReviewHistorySnapshots> page,
                                                          @Param("assetType") String assetType,
                                                          @Param("status") String status,
                                                          @Param("assetName") String assetName,
                                                          @Param("publisherName") String publisherName,
                                                          @Param("reviewerName") String reviewerName,
                                                          @Param("submitStartTime") LocalDateTime submitStartTime,
                                                          @Param("submitEndTime") LocalDateTime submitEndTime,
                                                          @Param("reviewedStartTime") LocalDateTime reviewedStartTime,
                                                          @Param("reviewedEndTime") LocalDateTime reviewedEndTime);
}
