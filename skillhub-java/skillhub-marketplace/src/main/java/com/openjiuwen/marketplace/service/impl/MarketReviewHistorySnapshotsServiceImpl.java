package com.openjiuwen.marketplace.service.impl;

import com.baomidou.mybatisplus.core.metadata.IPage;
import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import com.baomidou.mybatisplus.extension.service.impl.ServiceImpl;
import com.openjiuwen.marketplace.entity.MarketReviewHistorySnapshots;
import com.openjiuwen.marketplace.mapper.MarketReviewHistorySnapshotsMapper;
import com.openjiuwen.marketplace.service.MarketReviewHistorySnapshotsService;
import org.springframework.stereotype.Service;

import java.time.LocalDateTime;

/**
 * 审核历史快照表级服务实现。
 */
@Service
public class MarketReviewHistorySnapshotsServiceImpl
        extends ServiceImpl<MarketReviewHistorySnapshotsMapper, MarketReviewHistorySnapshots>
        implements MarketReviewHistorySnapshotsService {

    /**
     * 分页查询审核历史快照，不加载详情 JSON。
     */
    @Override
    public IPage<MarketReviewHistorySnapshots> selectHistoryPage(Page<MarketReviewHistorySnapshots> page,
                                                                 String assetType, String status,
                                                                 String assetName, String publisherName,
                                                                 String reviewerName,
                                                                 LocalDateTime submitStartTime,
                                                                 LocalDateTime submitEndTime,
                                                                 LocalDateTime reviewedStartTime,
                                                                 LocalDateTime reviewedEndTime) {
        return baseMapper.selectHistoryPage(page, assetType, status, assetName, publisherName,
                reviewerName, submitStartTime, submitEndTime,
                reviewedStartTime, reviewedEndTime);
    }
}
