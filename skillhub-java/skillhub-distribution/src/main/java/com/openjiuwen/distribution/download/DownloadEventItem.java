package com.openjiuwen.distribution.download;

import com.openjiuwen.common.enums.DownloadSource;

import java.time.LocalDateTime;

/**
 * 下载流水列表白名单字段；不输出消费者身份、客户端IP或其他实体字段。
 *
 * @param downloadEventId 下载请求流水ID
 * @param assetId 记录所属资产ID，资产被删除后仍按保留流水返回
 * @param versionId 下载请求的版本ID
 * @param source 下载来源，使用公共枚举编码web/api/cli
 * @param createTime 下载请求时间，按公共北京时间格式序列化
 */
public record DownloadEventItem(
        String downloadEventId,
        String assetId,
        String versionId,
        DownloadSource source,
        LocalDateTime createTime) {
}
