package com.openjiuwen.marketplace.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.openjiuwen.marketplace.entity.ViewEvents;
import org.apache.ibatis.annotations.Mapper;

/**
 * 浏览流水；用于浏览趋势与去重计数 Mapper。
 * 复杂 SQL 统一写在 resources/mapper/ViewEventsMapper.xml 中。
 */
@Mapper
public interface ViewEventsMapper extends BaseMapper<ViewEvents> {
}
