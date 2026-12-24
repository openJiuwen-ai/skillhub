package com.openjiuwen.iam.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.openjiuwen.iam.entity.MarketGroupAssetApprovals;
import org.apache.ibatis.annotations.Mapper;

/**
 * 群组资产上传审核表：普通用户把技能传到群组先落 pending，群主点通过后写 market_group_skill_grants，资产才对群成员可见 Mapper。
 * 复杂 SQL 统一写在 resources/mapper/MarketGroupAssetApprovalsMapper.xml 中。
 */
@Mapper
public interface MarketGroupAssetApprovalsMapper extends BaseMapper<MarketGroupAssetApprovals> {
}
