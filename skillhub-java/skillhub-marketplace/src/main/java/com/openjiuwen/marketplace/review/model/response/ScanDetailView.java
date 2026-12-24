package com.openjiuwen.marketplace.review.model.response;

import java.time.LocalDateTime;

/**
 * 扫描详情视图。
 *
 * @param scanId        扫描记录 ID
 * @param runId         审核记录（流程实例）ID
 * @param endpointName  扫描服务名称
 * @param method        扫描服务请求方法
 * @param url           扫描服务地址
 * @param timeoutSec    扫描服务超时时间（秒）
 * @param retryTimes    扫描服务失败重试次数
 * @param status        扫描状态
 * @param verdict       扫描结论
 * @param error         失败原因
 * @param startedAt     开始时间
 * @param finishedAt    结束时间
 * @param createTime    创建时间
 */
public record ScanDetailView(String scanId, String runId,
                             String endpointName, String method, String url,
                             int timeoutSec, int retryTimes,
                             String status, String verdict, String error,
                             LocalDateTime startedAt, LocalDateTime finishedAt,
                             LocalDateTime createTime) {
}
