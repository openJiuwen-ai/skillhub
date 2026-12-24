package com.openjiuwen.marketplace.review.model.response;

import java.time.LocalDateTime;

/**
 * 扫描服务视图。
 *
 * @param endpointId   扫描服务 ID
 * @param name         服务名称
 * @param method       请求方法
 * @param url          服务地址
 * @param headersJson  请求头模板 JSON，敏感请求头已脱敏
 * @param bodyTemplate 请求体模板 JSON
 * @param timeoutSec   单次请求超时时间（秒）
 * @param retryTimes   失败重试次数
 * @param enabled      是否启用
 * @param createdBy    创建人用户 ID
 * @param createTime   创建时间
 * @param updateBy     最后修改人用户 ID
 * @param updateTime   更新时间
 */
public record ScanEndpointView(String endpointId, String name, String method, String url, String headersJson,
                               String bodyTemplate, int timeoutSec, int retryTimes, boolean enabled,
                               String createdBy, LocalDateTime createTime,
                               String updateBy, LocalDateTime updateTime) {
}
