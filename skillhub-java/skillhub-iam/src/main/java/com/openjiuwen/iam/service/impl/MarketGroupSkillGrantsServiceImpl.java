package com.openjiuwen.iam.service.impl;

import com.baomidou.mybatisplus.extension.service.impl.ServiceImpl;
import com.openjiuwen.iam.entity.MarketGroupSkillGrants;
import com.openjiuwen.iam.mapper.MarketGroupSkillGrantsMapper;
import com.openjiuwen.iam.service.MarketGroupSkillGrantsService;
import org.springframework.stereotype.Service;

/**
 * 群组技能授权：version_id NULL=全部版本，非空=单版本；无改绑；撤销即删行 服务实现。
 */
@Service
public class MarketGroupSkillGrantsServiceImpl extends ServiceImpl<MarketGroupSkillGrantsMapper, MarketGroupSkillGrants> implements MarketGroupSkillGrantsService {
}
