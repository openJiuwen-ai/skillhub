package com.openjiuwen.iam.service;

import com.baomidou.mybatisplus.extension.service.IService;
import com.openjiuwen.iam.entity.MarketGroupAccessKeys;

/**
 * 群组访问密钥，群组级、不绑定成员；存完整明文、展示脱敏；删除即失效，无过期 表级服务接口（模块内表级服务接口）。
 * 具体实现位于 com.openjiuwen.iam.service.impl。
 */
public interface MarketGroupAccessKeysService extends IService<MarketGroupAccessKeys> {
}
