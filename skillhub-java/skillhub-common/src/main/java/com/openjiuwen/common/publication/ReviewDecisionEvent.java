package com.openjiuwen.common.publication;

import com.openjiuwen.common.enums.ReviewStatus;

/**
 * 人工审核决策事务事件；审核通过与驳回由治理模块在事务提交前写入审计和发布者通知。
 *
 * @param reviewRecordId 审核记录 ID
 * @param assetId 资产 ID
 * @param versionId 版本 ID
 * @param assetName 资产包名
 * @param displayName 资产显示名
 * @param version 版本号
 * @param publisherId 发布者用户 ID
 * @param reviewerId 审核人用户 ID
 * @param decision 审核决策：仅 APPROVED / REJECTED
 * @param rejectReason 驳回原因，通过时为空
 */
public record ReviewDecisionEvent(String reviewRecordId, String assetId, String versionId,
                                  String assetName, String displayName, String version,
                                  String publisherId, String reviewerId,
                                  ReviewStatus decision, String rejectReason) {
}
