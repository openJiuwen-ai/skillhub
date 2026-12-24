package com.openjiuwen.marketplace.lifecycle;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;

/**
 * 整体资产状态变更请求，不接受操作者、角色或版本状态作为可信输入。
 * @param assetId 目标资产ID
 * @param status offline下架、published恢复、deprecated废弃
 */
public record AssetLifecycleRequest(@NotBlank @Size(max = 50) String assetId,
                                    @NotNull AssetLifecycleStatus status) { }
