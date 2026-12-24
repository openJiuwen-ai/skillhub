package com.openjiuwen.marketplace.review.model.request;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;

/**
 * 人工审核决策请求。
 *
 * @param reviewRecordId 审核记录 ID
 * @param decision       审核决策：approved 通过 / rejected 驳回（统一使用 ReviewStatus 编码）
 * @param rejectReason   驳回原因，驳回时必填
 */
public record ReviewDecisionRequest(
        @NotBlank(message = "请选择审核记录")
        @Size(max = 50, message = "审核记录 ID 长度不能超过 50")
        String reviewRecordId,

        @NotBlank(message = "请选择审核决策")
        @Pattern(regexp = "(?i)approved|rejected", message = "审核决策仅支持 approved 或 rejected")
        String decision,

        @Size(max = 500, message = "驳回原因不能超过 500 个字符")
        String rejectReason) {
}
