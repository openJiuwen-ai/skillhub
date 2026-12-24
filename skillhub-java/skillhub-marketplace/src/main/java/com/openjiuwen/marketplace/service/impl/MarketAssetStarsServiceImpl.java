package com.openjiuwen.marketplace.service.impl;

import com.baomidou.mybatisplus.extension.service.impl.ServiceImpl;
import com.openjiuwen.marketplace.entity.MarketAssetStars;
import com.openjiuwen.marketplace.mapper.MarketAssetStarsMapper;
import com.openjiuwen.marketplace.service.MarketAssetStarsService;
import org.springframework.stereotype.Service;

/**
 * 收藏关系表；取消收藏删除记录，收藏数查询时聚合 服务实现。
 */
@Service
public class MarketAssetStarsServiceImpl extends ServiceImpl<MarketAssetStarsMapper, MarketAssetStars> implements MarketAssetStarsService {
}
