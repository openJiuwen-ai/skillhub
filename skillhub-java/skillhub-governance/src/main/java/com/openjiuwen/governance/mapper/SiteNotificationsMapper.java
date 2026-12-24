package com.openjiuwen.governance.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.openjiuwen.governance.entity.SiteNotifications;
import org.apache.ibatis.annotations.Mapper;

/**
 * 站内通知；保留 90 天 Mapper。
 * 复杂 SQL 统一写在 resources/mapper/SiteNotificationsMapper.xml 中。
 */
@Mapper
public interface SiteNotificationsMapper extends BaseMapper<SiteNotifications> {
}
