package com.openjiuwen.iam.service.impl;

import com.baomidou.mybatisplus.extension.service.impl.ServiceImpl;
import com.openjiuwen.iam.entity.MarketGroups;
import com.openjiuwen.iam.mapper.MarketGroupsMapper;
import com.openjiuwen.iam.service.MarketGroupsService;
import org.springframework.stereotype.Service;

/**
 * 群组表；一律私有，仅群主邀请成员入组；无标签、无软删，删除即物理删 服务实现。
 */
@Service
public class MarketGroupsServiceImpl extends ServiceImpl<MarketGroupsMapper, MarketGroups> implements MarketGroupsService {
}
