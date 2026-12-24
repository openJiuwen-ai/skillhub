package com.openjiuwen.distribution.service;

import com.baomidou.mybatisplus.extension.service.IService;
import com.openjiuwen.distribution.entity.DownloadEvents;
import com.openjiuwen.common.result.PageResult;
import com.openjiuwen.distribution.download.DownloadEventItem;
import com.openjiuwen.distribution.download.DownloadEventQuery;

/**
 * 下载流水；保留 13 个月，用于统计与对账 表级服务接口（模块内表级服务接口）。
 * 具体实现位于 com.openjiuwen.distribution.service.impl。
 */
public interface DownloadEventsService extends IService<DownloadEvents> {
    /** 分页读取全部保留流水；total不受页码、当前页条数或资产状态影响。 */
    PageResult<DownloadEventItem> queryPage(DownloadEventQuery query);
}
