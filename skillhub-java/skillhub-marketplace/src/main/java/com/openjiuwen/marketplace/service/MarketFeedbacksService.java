package com.openjiuwen.marketplace.service;

import com.baomidou.mybatisplus.extension.service.IService;
import com.openjiuwen.marketplace.entity.MarketFeedbacks;

/**
 * 用户反馈表；问题描述 + 作者回复，不存模型/推理参数 表级服务接口（模块内表级服务接口）。
 * 具体实现位于 com.openjiuwen.marketplace.service.impl。
 */
public interface MarketFeedbacksService extends IService<MarketFeedbacks> {
}
