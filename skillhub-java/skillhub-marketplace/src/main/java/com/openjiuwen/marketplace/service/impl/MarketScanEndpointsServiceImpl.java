package com.openjiuwen.marketplace.service.impl;

import com.baomidou.mybatisplus.extension.service.impl.ServiceImpl;
import com.openjiuwen.marketplace.entity.MarketScanEndpoints;
import com.openjiuwen.marketplace.mapper.MarketScanEndpointsMapper;
import com.openjiuwen.marketplace.service.MarketScanEndpointsService;
import org.springframework.stereotype.Service;

/**
 * 外部扫描/能力服务配置；以请求头+请求体模板调用外部服务，审核流程节点引用 服务实现。
 */
@Service
public class MarketScanEndpointsServiceImpl extends ServiceImpl<MarketScanEndpointsMapper, MarketScanEndpoints> implements MarketScanEndpointsService {
}
