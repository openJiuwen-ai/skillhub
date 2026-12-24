package com.openjiuwen.marketplace.service.impl;

import com.baomidou.mybatisplus.extension.service.impl.ServiceImpl;
import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import com.openjiuwen.marketplace.entity.MarketAssetFiles;
import com.openjiuwen.marketplace.mapper.MarketAssetFilesMapper;
import com.openjiuwen.marketplace.service.MarketAssetFilesService;
import org.springframework.stereotype.Service;
import java.util.List;
import java.util.Objects;

/**
 * 版本包内文件清单；只存路径与校验值，不存文件内容 服务实现。
 */
@Service
public class MarketAssetFilesServiceImpl extends ServiceImpl<MarketAssetFilesMapper, MarketAssetFiles> implements MarketAssetFilesService {
    /** 简单单表读取复用MyBatis-Plus参数绑定，不访问对象存储，不在内存中混合其他版本的记录。 */
    @Override
    public List<MarketAssetFiles> findByVersion(String versionId) {
        return list(Wrappers.<MarketAssetFiles>lambdaQuery()
                .eq(MarketAssetFiles::getVersionId, Objects.requireNonNull(versionId, "versionId"))
                .orderByAsc(MarketAssetFiles::getPath, MarketAssetFiles::getFileId));
    }
}
