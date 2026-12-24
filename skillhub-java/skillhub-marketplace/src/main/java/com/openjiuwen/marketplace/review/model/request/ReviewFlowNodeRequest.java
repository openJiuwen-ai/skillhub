package com.openjiuwen.marketplace.review.model.request;

import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;

/**
 * 审核流程节点请求参数。
 *
 * @param endpointId  扫描服务 ID
 * @param sortNo      节点顺序号
 * @param enabled     节点是否启用
 * @param blockOnFail 失败是否阻塞人工审核
 */
public record ReviewFlowNodeRequest(
        @NotBlank(message = "请选择扫描服务")
        @Size(max = 50, message = "扫描服务选择不正确，请刷新后重试")
        String endpointId,

        @NotNull(message = "节点顺序号不能为空")
        @Min(value = 1, message = "节点顺序号必须大于 0")
        Integer sortNo,

        @NotNull(message = "请设置节点是否启用")
        Boolean enabled,

        @NotNull(message = "请设置节点失败时是否阻塞")
        Boolean blockOnFail) {
}
