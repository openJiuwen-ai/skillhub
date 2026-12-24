package com.openjiuwen.governance.mapper;

import lombok.AllArgsConstructor;
import lombok.Data;
import lombok.NoArgsConstructor;

/**
 * 按日统计计数行。
 */
@Data
@NoArgsConstructor
@AllArgsConstructor
public class StatsDailyCount {

    /** 日期（yyyy-MM-dd） */
    private String day;

    /** 数量 */
    private long count;
}
