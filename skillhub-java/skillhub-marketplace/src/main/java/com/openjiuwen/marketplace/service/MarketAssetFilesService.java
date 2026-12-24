package com.openjiuwen.marketplace.service;

import com.baomidou.mybatisplus.extension.service.IService;
import com.openjiuwen.marketplace.entity.MarketAssetFiles;
import java.util.List;

/**
 * 版本包内文件清单；只存路径与校验值，不存文件内容 表级服务接口（模块内表级服务接口）。
 * 具体实现位于 com.openjiuwen.marketplace.service.impl。
 */
public interface MarketAssetFilesService extends IService<MarketAssetFiles> {
    /** 按版本读取全部文件并稳定排序；调用方先完成资产归属及可见版本检查。 */
    List<MarketAssetFiles> findByVersion(String versionId);
}
