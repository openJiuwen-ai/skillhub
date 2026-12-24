package com.openjiuwen.marketplace.review.model.request;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;

/**
 * 审核流程启停请求参数。
 *
 * @param flowId  流程 ID
 * @param enabled 是否启用
 */
public record ReviewFlowToggleRequest(
        @NotBlank(message = "请选择审核流程")
        String flowId,

        @NotNull(message = "请选择启用或停用")
        Boolean enabled) {
}
