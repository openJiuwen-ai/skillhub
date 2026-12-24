package com.openjiuwen.governance.service.impl;

import com.baomidou.mybatisplus.extension.service.impl.ServiceImpl;
import com.openjiuwen.governance.entity.SiteNotifications;
import com.openjiuwen.governance.mapper.SiteNotificationsMapper;
import com.openjiuwen.governance.service.SiteNotificationsService;
import org.springframework.stereotype.Service;

/**
 * 站内通知；保留 90 天 服务实现。
 */
@Service
public class SiteNotificationsServiceImpl extends ServiceImpl<SiteNotificationsMapper, SiteNotifications> implements SiteNotificationsService {
}
