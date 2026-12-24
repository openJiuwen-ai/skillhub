package com.openjiuwen.marketplace.review.model.request;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotEmpty;
import jakarta.validation.constraints.Size;

import java.util.List;

/**
 * 审核流程删除请求参数。
 *
 * @param flowIds 要删除的流程 ID 列表
 */
public record ReviewFlowDeleteRequest(
        @NotEmpty(message = "请选择要删除的审核流程")
        @Size(max = 100, message = "一次最多删除 100 个审核流程")
        List<@NotBlank(message = "审核流程 ID 不能为空") String> flowIds) {
}
