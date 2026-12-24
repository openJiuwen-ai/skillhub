package com.openjiuwen.marketplace.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.openjiuwen.marketplace.entity.MarketFeedbacks;
import org.apache.ibatis.annotations.Mapper;

/**
 * 用户反馈表；问题描述 + 作者回复，不存模型/推理参数 Mapper。
 * 复杂 SQL 统一写在 resources/mapper/MarketFeedbacksMapper.xml 中。
 */
@Mapper
public interface MarketFeedbacksMapper extends BaseMapper<MarketFeedbacks> {
}
