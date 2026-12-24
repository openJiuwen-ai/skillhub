package com.openjiuwen.marketplace.service.impl;

import com.baomidou.mybatisplus.core.metadata.IPage;
import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import com.baomidou.mybatisplus.extension.service.impl.ServiceImpl;
import com.openjiuwen.marketplace.entity.MarketReviewRecords;
import com.openjiuwen.marketplace.mapper.MarketReviewRecordsMapper;
import com.openjiuwen.marketplace.service.MarketReviewRecordsService;
import com.openjiuwen.marketplace.review.model.internal.ReviewQueueRow;
import org.springframework.stereotype.Service;

import java.time.LocalDateTime;

/**
 * 审核登记与真相源；同一版本可多次送审（驳回后重发），取最新一条为准；通过后版本锁定不再送审；通过无备注、驳回必填 reject_reason；扫描明细见 market_asset_scans 服务实现。
 */
@Service
public class MarketReviewRecordsServiceImpl extends ServiceImpl<MarketReviewRecordsMapper, MarketReviewRecords> implements MarketReviewRecordsService {

    /**
     * 分页查询审核队列，联表补充资产、版本、发布人与审核人信息。
     *
     * @param page            分页参数
     * @param assetType       资产类型编码，可为空
     * @param status          审核状态编码，可为空
     * @param assetName       资产名称关键字，可为空
     * @param publisherName   发布人名称关键字，可为空
     * @param submitStartTime 提交开始时间，可为空
     * @param submitEndTime   提交结束时间，可为空
     * @return 审核队列分页结果
     */
    @Override
    public IPage<ReviewQueueRow> selectReviewQueuePage(Page<ReviewQueueRow> page, String assetType,
                                                       String status, String assetName, String publisherName,
                                                       LocalDateTime submitStartTime, LocalDateTime submitEndTime) {
        return baseMapper.selectReviewQueuePage(page, assetType, status, assetName, publisherName,
                submitStartTime, submitEndTime);
    }
}
