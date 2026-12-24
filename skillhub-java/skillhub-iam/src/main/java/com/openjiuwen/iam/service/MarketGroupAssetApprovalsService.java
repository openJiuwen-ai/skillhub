package com.openjiuwen.iam.service;

import com.baomidou.mybatisplus.extension.service.IService;
import com.openjiuwen.iam.entity.MarketGroupAssetApprovals;

/**
 * 群组资产上传审核表：普通用户把技能传到群组先落 pending，群主点通过后写 market_group_skill_grants，资产才对群成员可见 表级服务接口（模块内表级服务接口）。
 * 具体实现位于 com.openjiuwen.iam.service.impl。
 */
public interface MarketGroupAssetApprovalsService extends IService<MarketGroupAssetApprovals> {
}
