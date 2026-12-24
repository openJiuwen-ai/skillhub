package com.openjiuwen.marketplace.lifecycle;

import jakarta.validation.constraints.*;

/**
 * 版本删除请求；不接受资产ID、对象Key、操作者或角色替代服务端校验。
 * @param versionId 目标版本ID
 * @param confirmDeleteAsset 删除最后版本时须明确true，省略或null表示未确认
 */
public record VersionDeleteRequest(@NotBlank @Size(max = 50) String versionId, Boolean confirmDeleteAsset) { }
