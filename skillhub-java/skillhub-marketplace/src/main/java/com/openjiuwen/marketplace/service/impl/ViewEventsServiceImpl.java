package com.openjiuwen.marketplace.service.impl;

import com.baomidou.mybatisplus.extension.service.impl.ServiceImpl;
import com.openjiuwen.marketplace.entity.ViewEvents;
import com.openjiuwen.marketplace.mapper.ViewEventsMapper;
import com.openjiuwen.marketplace.service.ViewEventsService;
import org.springframework.stereotype.Service;

/**
 * 浏览流水；用于浏览趋势与去重计数 服务实现。
 */
@Service
public class ViewEventsServiceImpl extends ServiceImpl<ViewEventsMapper, ViewEvents> implements ViewEventsService {
}
