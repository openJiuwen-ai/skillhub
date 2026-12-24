package com.openjiuwen.marketplace.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.openjiuwen.marketplace.entity.MarketScanEndpoints;
import org.apache.ibatis.annotations.Mapper;

/**
 * 外部扫描/能力服务配置；以请求头+请求体模板调用外部服务，审核流程节点引用 Mapper。
 * 复杂 SQL 统一写在 resources/mapper/MarketScanEndpointsMapper.xml 中。
 */
@Mapper
public interface MarketScanEndpointsMapper extends BaseMapper<MarketScanEndpoints> {
}
