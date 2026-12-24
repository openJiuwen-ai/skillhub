package com.openjiuwen.iam.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.openjiuwen.iam.entity.MarketGroups;
import org.apache.ibatis.annotations.Mapper;

/**
 * 群组表；一律私有，仅群主邀请成员入组；无标签、无软删，删除即物理删 Mapper。
 * 复杂 SQL 统一写在 resources/mapper/MarketGroupsMapper.xml 中。
 */
@Mapper
public interface MarketGroupsMapper extends BaseMapper<MarketGroups> {
}
