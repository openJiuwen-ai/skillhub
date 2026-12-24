package com.openjiuwen.marketplace.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.openjiuwen.marketplace.entity.MarketAssetStars;
import org.apache.ibatis.annotations.Mapper;

/**
 * 收藏关系表；取消收藏删除记录，收藏数查询时聚合 Mapper。
 * 复杂 SQL 统一写在 resources/mapper/MarketAssetStarsMapper.xml 中。
 */
@Mapper
public interface MarketAssetStarsMapper extends BaseMapper<MarketAssetStars> {
}
