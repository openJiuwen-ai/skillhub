package com.openjiuwen.marketplace.lifecycle;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;

/** 废弃资产整体删除请求；操作者身份和权限仅从统一登录主体取得。 */
public record AssetDeleteRequest(@NotBlank @Size(max = 50) @Pattern(regexp = "\\S+") String assetId) {
}
