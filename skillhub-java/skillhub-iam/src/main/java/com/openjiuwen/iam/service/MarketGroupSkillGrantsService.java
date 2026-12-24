package com.openjiuwen.iam.service;

import com.baomidou.mybatisplus.extension.service.IService;
import com.openjiuwen.iam.entity.MarketGroupSkillGrants;

/**
 * 群组技能授权：version_id NULL=全部版本，非空=单版本；无改绑；撤销即删行 表级服务接口（模块内表级服务接口）。
 * 具体实现位于 com.openjiuwen.iam.service.impl。
 */
public interface MarketGroupSkillGrantsService extends IService<MarketGroupSkillGrants> {
}
