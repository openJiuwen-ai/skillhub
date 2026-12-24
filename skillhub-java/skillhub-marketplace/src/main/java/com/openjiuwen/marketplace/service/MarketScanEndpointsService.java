package com.openjiuwen.marketplace.service;

import com.baomidou.mybatisplus.extension.service.IService;
import com.openjiuwen.marketplace.entity.MarketScanEndpoints;

/**
 * 外部扫描/能力服务配置；以请求头+请求体模板调用外部服务，审核流程节点引用 表级服务接口（模块内表级服务接口）。
 * 具体实现位于 com.openjiuwen.marketplace.service.impl。
 */
public interface MarketScanEndpointsService extends IService<MarketScanEndpoints> {
}
