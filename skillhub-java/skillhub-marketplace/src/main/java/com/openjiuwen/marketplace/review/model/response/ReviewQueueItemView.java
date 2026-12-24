package com.openjiuwen.marketplace.review.model.response;

import java.time.LocalDateTime;

/**
 * 待审核队列列表项视图。
 *
 * @param reviewRecordId 审核登记 ID
 * @param assetId        资产 ID
 * @param assetName      资产名称
 * @param version        版本号
 * @param publisherName  发布人名称
 * @param createTime     创建时间
 * @param updateTime     更新时间
 * @param status            审核状态中文
 * @param builtInScanFailed 内置扫描是否失败，失败时审核记录保持扫描中，等待人工驳回
 */
public record ReviewQueueItemView(String reviewRecordId, String assetId, String assetName,
                                  String version, String publisherName,
                                  LocalDateTime createTime, LocalDateTime updateTime,
                                  String status, boolean builtInScanFailed) {
}
