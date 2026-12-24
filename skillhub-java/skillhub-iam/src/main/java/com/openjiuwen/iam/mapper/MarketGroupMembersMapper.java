package com.openjiuwen.iam.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.openjiuwen.iam.entity.MarketGroupMembers;
import org.apache.ibatis.annotations.Mapper;

/**
 * 群组成员表；仅群主可增删成员；角色/邀请人/名称快照均不落库 Mapper。
 * 复杂 SQL 统一写在 resources/mapper/MarketGroupMembersMapper.xml 中。
 */
@Mapper
public interface MarketGroupMembersMapper extends BaseMapper<MarketGroupMembers> {
}
