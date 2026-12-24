package com.openjiuwen.marketplace.service.impl;

import com.baomidou.mybatisplus.extension.service.impl.ServiceImpl;
import com.openjiuwen.marketplace.entity.MarketAssetScans;
import com.openjiuwen.marketplace.mapper.MarketAssetScansMapper;
import com.openjiuwen.marketplace.service.MarketAssetScansService;
import org.springframework.stereotype.Service;

/**
 * 代码扫描记录；扫描规范内置扫描 Skill，表内只记资产/版本/时间/结论 服务实现。
 */
@Service
public class MarketAssetScansServiceImpl extends ServiceImpl<MarketAssetScansMapper, MarketAssetScans> implements MarketAssetScansService {
}
