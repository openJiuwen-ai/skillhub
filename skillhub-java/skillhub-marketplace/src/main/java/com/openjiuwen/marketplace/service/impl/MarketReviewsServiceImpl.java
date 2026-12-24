package com.openjiuwen.marketplace.service.impl;

import com.baomidou.mybatisplus.extension.service.impl.ServiceImpl;
import com.openjiuwen.marketplace.entity.MarketReviews;
import com.openjiuwen.marketplace.mapper.MarketReviewsMapper;
import com.openjiuwen.marketplace.service.MarketReviewsService;
import org.springframework.stereotype.Service;

/**
 * 评价表；一人多条、不可修改；均分与评价条数查询时聚合 服务实现。
 */
@Service
public class MarketReviewsServiceImpl extends ServiceImpl<MarketReviewsMapper, MarketReviews> implements MarketReviewsService {
}
