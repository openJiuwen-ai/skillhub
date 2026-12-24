package com.openjiuwen.marketplace.review.model.request;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;

/**
 * 失败扫描节点重试请求。
 *
 * @param reviewRecordId 审核记录 ID
 * @param scanId         失败扫描记录 ID
 */
public record ScanRetryRequest(
        @NotBlank(message = "请选择审核记录")
        @Size(max = 50, message = "审核记录 ID 长度不能超过 50")
        String reviewRecordId,

        @NotBlank(message = "请选择要重试的扫描记录")
        @Size(max = 50, message = "扫描记录 ID 长度不能超过 50")
        String scanId) {
}
