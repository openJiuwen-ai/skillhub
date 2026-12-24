package com.openjiuwen.iam.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.openjiuwen.iam.entity.MarketGroupSkillGrants;
import org.apache.ibatis.annotations.Mapper;

/**
 * 群组技能授权：version_id NULL=全部版本，非空=单版本；无改绑；撤销即删行 Mapper。
 * 复杂 SQL 统一写在 resources/mapper/MarketGroupSkillGrantsMapper.xml 中。
 */
@Mapper
public interface MarketGroupSkillGrantsMapper extends BaseMapper<MarketGroupSkillGrants> {
}
