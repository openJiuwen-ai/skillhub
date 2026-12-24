package com.openjiuwen.marketplace.lifecycle;

import com.openjiuwen.common.enums.PublishResult;

/**
 * 状态变更结果，仅返回标识和发布结果，不暴露数据库实体或对象路径。
 * @param assetId 所属资产ID
 * @param versionId 操作的版本ID
 * @param version 操作的版本号
 * @param publishResult 操作后的offline或success
 * @param effectiveVersionId 资产对外有效版本ID，无可用版本或资产未发布时为空
 * @param effectiveVersion 当前对外版本号，可空；用户授权范围仍由各读取接口独立校验
 * @param changed 是否发生真实状态变更，重复请求为false
 */
public record VersionLifecycleResponse(String assetId, String versionId, String version, PublishResult publishResult,
        String effectiveVersionId, String effectiveVersion, boolean changed) { }
