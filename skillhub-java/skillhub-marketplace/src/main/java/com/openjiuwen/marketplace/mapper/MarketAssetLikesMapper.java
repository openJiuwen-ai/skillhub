package com.openjiuwen.marketplace.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.openjiuwen.marketplace.entity.MarketAssetLikes;
import org.apache.ibatis.annotations.Mapper;

/**
 * 点赞关系表；取消点赞删除记录，点赞数查询时聚合 Mapper。
 * 复杂 SQL 统一写在 resources/mapper/MarketAssetLikesMapper.xml 中。
 */
@Mapper
public interface MarketAssetLikesMapper extends BaseMapper<MarketAssetLikes> {
}
