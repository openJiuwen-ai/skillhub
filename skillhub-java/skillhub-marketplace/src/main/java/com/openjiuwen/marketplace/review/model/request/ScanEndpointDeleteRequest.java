package com.openjiuwen.marketplace.review.model.request;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotEmpty;
import jakarta.validation.constraints.Size;

import java.util.List;

/**
 * 扫描服务删除请求参数。
 *
 * @param endpointIds 要删除的扫描服务 ID 列表
 */
public record ScanEndpointDeleteRequest(
        @NotEmpty(message = "请选择要删除的扫描服务")
        @Size(max = 100, message = "一次最多删除 100 个扫描服务")
        List<@NotBlank(message = "扫描服务 ID 不能为空") String> endpointIds) {
}
