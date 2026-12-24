package com.openjiuwen.distribution.statistics;

import com.openjiuwen.distribution.mapper.DownloadEventsMapper;
import com.openjiuwen.common.enums.ConsumerType;
import com.openjiuwen.common.statistics.*;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import java.util.Objects;

/** 下载表归属模块提供只读聚合，不依赖MinIO或检索开关，不写流水。 */
@Service
@RequiredArgsConstructor
public class DefaultAssetDownloadStatisticsReader implements AssetDownloadStatisticsReader {
    /** 下载流水唯一Mapper，其他模块只使用common契约。 */
    private final DownloadEventsMapper downloads;

    /** 仅查询当前保留数据；不把流水请求数包装成下载完成数。 */
    @Override public AssetDownloadStatistics read(String assetId, String userId) {
        Objects.requireNonNull(assetId, "assetId");
        return downloads.selectAssetStatistics(assetId, userId, ConsumerType.USER.getCode());
    }

}
