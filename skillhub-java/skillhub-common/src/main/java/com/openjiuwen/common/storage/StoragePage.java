package com.openjiuwen.common.storage;

import java.util.List;

/** 对象 Key 分页结果，nextCursor 为空表示结束。 */
public record StoragePage(List<String> keys, String nextCursor) {
    /** 保存不可变列表。 */
    public StoragePage {
        keys = List.copyOf(keys);
    }
}
