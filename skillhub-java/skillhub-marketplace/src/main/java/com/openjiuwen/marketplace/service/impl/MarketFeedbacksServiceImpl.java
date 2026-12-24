package com.openjiuwen.marketplace.service.impl;

import com.baomidou.mybatisplus.extension.service.impl.ServiceImpl;
import com.openjiuwen.marketplace.entity.MarketFeedbacks;
import com.openjiuwen.marketplace.mapper.MarketFeedbacksMapper;
import com.openjiuwen.marketplace.service.MarketFeedbacksService;
import org.springframework.stereotype.Service;

/**
 * 用户反馈表；问题描述 + 作者回复，不存模型/推理参数 服务实现。
 */
@Service
public class MarketFeedbacksServiceImpl extends ServiceImpl<MarketFeedbacksMapper, MarketFeedbacks> implements MarketFeedbacksService {
}
