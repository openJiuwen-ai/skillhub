package com.openjiuwen.common.event;

import com.openjiuwen.common.enums.SearchIndexRebuildMode;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.io.Serializable;
import java.time.LocalDateTime;

/**
 * 检索索引重建事件。
 *
 * <p>由 governance 在 ShedLock 保护的索引重建任务中发布，asset-public 的检索索引模块监听并执行
 * 增量/全量索引构建。监听器应在当前线程同步执行，异常向上抛出，使任务状态能够正确记录为失败。
 */
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class SearchIndexRebuildEvent implements Serializable {

    private static final long serialVersionUID = 1L;

    /** 重建任务 ID */
    private String taskId;

    /** 重建模式 */
    private SearchIndexRebuildMode mode;

    /** 触发时间（北京时间） */
    private LocalDateTime requestedAt;
}
