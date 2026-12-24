package com.openjiuwen.marketplace.review.model.request;

import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotEmpty;
import jakarta.validation.constraints.Size;

import java.util.List;

/**
 * 审核流程保存请求参数。
 *
 * @param flowId   流程 ID，新增时为空，更新时必填
 * @param flowName 流程名称
 * @param nodes    流程节点列表
 */
public record ReviewFlowSaveRequest(
        @Size(max = 50, message = "流程 ID 长度不能超过 50")
        String flowId,

        @NotBlank(message = "请输入流程名称")
        @Size(max = 128, message = "流程名称长度不能超过 128")
        String flowName,

        @NotEmpty(message = "请至少添加一个流程节点")
        @Valid
        List<ReviewFlowNodeRequest> nodes) {
}
