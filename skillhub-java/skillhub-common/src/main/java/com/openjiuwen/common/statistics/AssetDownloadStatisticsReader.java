package com.openjiuwen.common.statistics;

/** 下载统计跨模块只读契约；实现位于download_events唯一归属的distribution，不共享该表实体或Mapper。 */
public interface AssetDownloadStatisticsReader {
    /** 在资源准入通过后读取指定资产统计；userId来自可信身份，匿名传null。 */
    AssetDownloadStatistics read(String assetId, String userId);

}
