package com.openjiuwen.iam.service.impl;

import com.baomidou.mybatisplus.extension.service.impl.ServiceImpl;
import com.openjiuwen.iam.entity.MarketGroupAccessKeys;
import com.openjiuwen.iam.mapper.MarketGroupAccessKeysMapper;
import com.openjiuwen.iam.service.MarketGroupAccessKeysService;
import org.springframework.stereotype.Service;

/**
 * 群组访问密钥，群组级、不绑定成员；存完整明文、展示脱敏；删除即失效，无过期 服务实现。
 */
@Service
public class MarketGroupAccessKeysServiceImpl extends ServiceImpl<MarketGroupAccessKeysMapper, MarketGroupAccessKeys> implements MarketGroupAccessKeysService {
}
