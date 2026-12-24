package com.openjiuwen.marketplace.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.openjiuwen.marketplace.entity.MarketReviews;
import org.apache.ibatis.annotations.Mapper;

/**
 * 评价表；一人多条、不可修改；均分与评价条数查询时聚合 Mapper。
 * 复杂 SQL 统一写在 resources/mapper/MarketReviewsMapper.xml 中。
 */
@Mapper
public interface MarketReviewsMapper extends BaseMapper<MarketReviews> {
}
