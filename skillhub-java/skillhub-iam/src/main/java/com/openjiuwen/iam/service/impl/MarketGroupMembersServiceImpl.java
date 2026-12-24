package com.openjiuwen.iam.service.impl;

import com.baomidou.mybatisplus.extension.service.impl.ServiceImpl;
import com.openjiuwen.iam.entity.MarketGroupMembers;
import com.openjiuwen.iam.mapper.MarketGroupMembersMapper;
import com.openjiuwen.iam.service.MarketGroupMembersService;
import org.springframework.stereotype.Service;

/**
 * 群组成员表；仅群主可增删成员；角色/邀请人/名称快照均不落库 服务实现。
 */
@Service
public class MarketGroupMembersServiceImpl extends ServiceImpl<MarketGroupMembersMapper, MarketGroupMembers> implements MarketGroupMembersService {
}
