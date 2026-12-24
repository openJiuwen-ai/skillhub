package com.openjiuwen.distribution.search.index;

import jakarta.validation.constraints.*;
import java.util.List;

/** 管理员同步构建请求；full遍历全部资产，incremental只重算指定资产，不接受客户端提供文本或向量。 */
public record RebuildIndexRequest(@NotBlank @Pattern(regexp = "full|incremental") String mode,
                                  @Size(max = 100) List<@NotBlank @Pattern(regexp = "[A-Za-z0-9_-]{1,50}") String> assetIds) {
    /** full禁止附加筛选，防止调用方误把局部刷新当成全量清理；增量必须显式指定ID。 */
    @AssertTrue(message = "full不能指定assetIds，incremental必须提供1至100个assetIds")
    public boolean isScopeValid() {
        return "full".equals(mode) ? assetIds == null || assetIds.isEmpty()
                : "incremental".equals(mode) && assetIds != null && !assetIds.isEmpty() && assetIds.size() <= 100;
    }
}
