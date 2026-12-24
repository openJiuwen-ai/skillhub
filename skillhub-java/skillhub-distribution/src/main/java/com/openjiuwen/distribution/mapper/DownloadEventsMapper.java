package com.openjiuwen.distribution.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.openjiuwen.distribution.entity.DownloadEvents;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import com.openjiuwen.common.statistics.AssetDownloadStatistics;

/**
 * 下载流水；保留 13 个月，用于统计与对账 Mapper。
 * 复杂 SQL 统一写在 resources/mapper/DownloadEventsMapper.xml 中。
 */
@Mapper
public interface DownloadEventsMapper extends BaseMapper<DownloadEvents> {
    /** 当前保留流水中的请求数及可信用户是否下载，不返回任何流水明细。 */
    AssetDownloadStatistics selectAssetStatistics(@Param("assetId") String assetId, @Param("userId") String userId,
                                                  @Param("userType") String userType);
}
