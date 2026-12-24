package com.openjiuwen.marketplace.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.openjiuwen.marketplace.entity.MarketAssetFiles;
import org.apache.ibatis.annotations.Mapper;

/**
 * 版本包内文件清单；只存路径与校验值，不存文件内容 Mapper。
 * 复杂 SQL 统一写在 resources/mapper/MarketAssetFilesMapper.xml 中。
 */
@Mapper
public interface MarketAssetFilesMapper extends BaseMapper<MarketAssetFiles> {
}
