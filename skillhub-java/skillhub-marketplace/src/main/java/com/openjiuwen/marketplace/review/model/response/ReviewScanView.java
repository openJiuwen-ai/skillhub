package com.openjiuwen.marketplace.review.model.response;

import java.time.LocalDateTime;

/**
 * 审核详情中的扫描记录视图。
 *
 * @param scanId       扫描记录 ID
 * @param endpointId   扫描服务 ID，空=内置代码扫描
 * @param endpointName 扫描服务名称，内置扫描为空
 * @param status       扫描状态
 * @param verdict      扫描结论
 * @param error        失败原因
 * @param startedAt    开始时间
 * @param finishedAt   结束时间
 */
public record ReviewScanView(String scanId, String endpointId, String endpointName,
                             String status, String verdict, String error,
                             LocalDateTime startedAt, LocalDateTime finishedAt) {
}
