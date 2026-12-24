package com.openjiuwen.marketplace.service.impl;

import com.baomidou.mybatisplus.extension.service.impl.ServiceImpl;
import com.openjiuwen.marketplace.entity.MarketAssetLikes;
import com.openjiuwen.marketplace.mapper.MarketAssetLikesMapper;
import com.openjiuwen.marketplace.service.MarketAssetLikesService;
import org.springframework.stereotype.Service;

/**
 * 点赞关系表；取消点赞删除记录，点赞数查询时聚合 服务实现。
 */
@Service
public class MarketAssetLikesServiceImpl extends ServiceImpl<MarketAssetLikesMapper, MarketAssetLikes> implements MarketAssetLikesService {
}
