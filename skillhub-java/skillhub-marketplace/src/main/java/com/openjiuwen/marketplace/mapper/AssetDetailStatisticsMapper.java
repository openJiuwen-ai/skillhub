package com.openjiuwen.marketplace.mapper;

import com.openjiuwen.marketplace.detail.LocalAssetStatistics;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;

/** 仅查询本模块私有互动和浏览表；复杂聚合SQL在XML，不直接读其他模块私有表。 */
@Mapper
public interface AssetDetailStatisticsMapper {
    /** 资源准入后查询；userId仅来自可信用户身份，匿名传null。 */
    LocalAssetStatistics selectStatistics(@Param("assetId") String assetId, @Param("userId") String userId);
}
