package com.openjiuwen.common.statistics;

/**
 * 下载请求的只读聚合，不暴露流水、IP或凭据；统计范围为当前保留的流水。
 * @param requestCount 请求条数，不代表客户端下载完成数
 * @param downloadedByUser 当前可信用户是否有下载请求记录；匿名为false
 */
public record AssetDownloadStatistics(long requestCount, boolean downloadedByUser) { }
