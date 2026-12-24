package com.openjiuwen.marketplace.review.model.response;

import java.time.LocalDateTime;

/**
 * 审核历史列表项视图，数据全部来自审核历史快照表，不关联源表。
 *
 * @param reviewRecordId 审核登记 ID
 * @param assetId        资产 ID 快照
 * @param assetName      资产显示名称
 * @param assetType      资产类型
 * @param version        版本号
 * @param flowId         审核流程 ID
 * @param flowName       审核流程名称
 * @param publisherName  发布人名称
 * @param reviewerName   审核人名称
 * @param status         审核状态中文
 * @param reviewedAt     审结时间
 * @param rejectReason   驳回原因
 * @param submitTime     送审时间
 * @param updateTime     更新时间
 */
public record ReviewHistoryItemView(String reviewRecordId, String assetId, String assetName,
                                    String assetType, String version, String flowId, String flowName,
                                    String publisherName, String reviewerName, String status,
                                    LocalDateTime reviewedAt, String rejectReason,
                                    LocalDateTime submitTime, LocalDateTime updateTime) {
}
