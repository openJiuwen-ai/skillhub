package com.openjiuwen.governance.dto;

import com.fasterxml.jackson.annotation.JsonAlias;
import jakarta.validation.constraints.Size;
import lombok.Data;

/**
 * 检索索引重建请求。
 *
 * <p>mode 取值 incremental / full；未传时默认全量重建。兼容 type、rebuildType、scope 等字段别名。
 */
@Data
public class SearchIndexRebuildRequest {

    /** 重建模式：incremental 增量 / full 全量；空白时按全量处理 */
    @Size(max = 32, message = "mode 长度不能超过 32")
    @JsonAlias({"type", "rebuildType", "rebuild_type", "scope", "rebuildMode", "rebuild_mode"})
    private String mode;
}
