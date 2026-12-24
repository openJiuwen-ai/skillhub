package com.openjiuwen.iam.service;

import com.baomidou.mybatisplus.extension.service.IService;
import com.openjiuwen.iam.entity.MarketGroupMembers;

/**
 * 群组成员表；仅群主可增删成员；角色/邀请人/名称快照均不落库 表级服务接口（模块内表级服务接口）。
 * 具体实现位于 com.openjiuwen.iam.service.impl。
 */
public interface MarketGroupMembersService extends IService<MarketGroupMembers> {
}
