package com.openjiuwen.marketplace.lifecycle;

import com.openjiuwen.common.enums.Lifecycle;

/**
 * 资产状态变更结果，不包含实体、对象路径或凭据；有效版本仍需各读取入口独立校验授权范围。
 * @param assetId 目标资产ID
 * @param previousLifecycle 本次请求开始时的资产状态
 * @param lifecycle 操作后的资产状态
 * @param effectiveVersionId 操作后的对外有效版本ID，下架、废弃或无可用版本时为空
 * @param effectiveVersion 对外有效版本号，可空
 * @param changed 是否发生真实状态变更，重复相同目标为false
 */
public record AssetLifecycleResponse(String assetId, Lifecycle previousLifecycle, Lifecycle lifecycle,
        String effectiveVersionId, String effectiveVersion, boolean changed) { }
