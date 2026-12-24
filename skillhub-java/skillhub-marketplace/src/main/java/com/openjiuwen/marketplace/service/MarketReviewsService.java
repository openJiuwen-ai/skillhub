package com.openjiuwen.marketplace.service;

import com.baomidou.mybatisplus.extension.service.IService;
import com.openjiuwen.marketplace.entity.MarketReviews;

/**
 * 评价表；一人多条、不可修改；均分与评价条数查询时聚合 表级服务接口（模块内表级服务接口）。
 * 具体实现位于 com.openjiuwen.marketplace.service.impl。
 */
public interface MarketReviewsService extends IService<MarketReviews> {
}
