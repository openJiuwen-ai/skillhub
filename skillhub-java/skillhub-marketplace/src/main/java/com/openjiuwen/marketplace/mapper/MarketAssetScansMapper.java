package com.openjiuwen.marketplace.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.openjiuwen.marketplace.entity.MarketAssetScans;
import org.apache.ibatis.annotations.Mapper;

/**
 * 代码扫描记录；扫描规范内置扫描 Skill，表内只记资产/版本/时间/结论 Mapper。
 * 复杂 SQL 统一写在 resources/mapper/MarketAssetScansMapper.xml 中。
 */
@Mapper
public interface MarketAssetScansMapper extends BaseMapper<MarketAssetScans> {
}
