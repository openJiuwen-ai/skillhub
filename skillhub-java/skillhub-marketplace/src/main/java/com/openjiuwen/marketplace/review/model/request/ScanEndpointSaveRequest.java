package com.openjiuwen.marketplace.review.model.request;

import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;

/**
 * 扫描服务保存请求参数。
 *
 * @param endpointId   扫描服务 ID，新增时为空，编辑时必填
 * @param name         服务名称
 * @param method       请求方法，仅支持 GET / POST
 * @param url          服务地址，仅支持 HTTPS
 * @param headersJson  请求头模板 JSON
 * @param bodyTemplate 请求体模板 JSON
 * @param timeoutSec   单次请求超时时间（秒）
 * @param retryTimes   失败重试次数
 * @param enabled      是否启用，为空时按启用处理
 */
public record ScanEndpointSaveRequest(
        @Size(max = 50, message = "扫描服务 ID 长度不能超过 50")
        String endpointId,

        @NotBlank(message = "请输入扫描服务名称")
        @Size(max = 128, message = "服务名称长度不能超过 128")
        String name,

        @NotBlank(message = "请选择请求方法")
        String method,

        @NotBlank(message = "请输入服务地址")
        String url,

        String headersJson,

        String bodyTemplate,

        @NotNull(message = "请输入超时时间")
        @Min(value = 1, message = "超时时间必须大于 0")
        Integer timeoutSec,

        @NotNull(message = "请输入重试次数")
        @Min(value = 0, message = "重试次数不能为负数")
        Integer retryTimes,

        Boolean enabled) {
}
