package com.openjiuwen.iam.service.impl;

import com.baomidou.mybatisplus.extension.service.impl.ServiceImpl;
import com.openjiuwen.iam.entity.MarketGroupAssetApprovals;
import com.openjiuwen.iam.mapper.MarketGroupAssetApprovalsMapper;
import com.openjiuwen.iam.service.MarketGroupAssetApprovalsService;
import org.springframework.stereotype.Service;

/**
 * 群组资产上传审核表：普通用户把技能传到群组先落 pending，群主点通过后写 market_group_skill_grants，资产才对群成员可见 服务实现。
 */
@Service
public class MarketGroupAssetApprovalsServiceImpl extends ServiceImpl<MarketGroupAssetApprovalsMapper, MarketGroupAssetApprovals> implements MarketGroupAssetApprovalsService {
}
