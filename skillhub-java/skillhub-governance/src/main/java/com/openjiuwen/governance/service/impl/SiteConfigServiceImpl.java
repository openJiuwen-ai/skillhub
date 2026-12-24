package com.openjiuwen.governance.service.impl;

import com.baomidou.mybatisplus.extension.service.impl.ServiceImpl;
import com.openjiuwen.common.data.entity.SiteConfig;
import com.openjiuwen.common.data.mapper.SiteConfigMapper;
import com.openjiuwen.common.data.service.SiteConfigService;
import org.springframework.stereotype.Service;

/**
 * 站点配置；进程内缓存 30 秒，修改写审计 服务实现。
 */
@Service
public class SiteConfigServiceImpl extends ServiceImpl<SiteConfigMapper, SiteConfig> implements SiteConfigService {
}
