package com.openjiuwen.iam.service;

import com.baomidou.mybatisplus.extension.service.IService;
import com.openjiuwen.iam.entity.MarketGroups;

/**
 * 群组表；一律私有，仅群主邀请成员入组；无标签、无软删，删除即物理删 表级服务接口（模块内表级服务接口）。
 * 具体实现位于 com.openjiuwen.iam.service.impl。
 */
public interface MarketGroupsService extends IService<MarketGroups> {
}
