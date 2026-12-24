package com.openjiuwen.governance.dto;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.time.LocalDate;
import java.util.List;

/**
 * 统计趋势响应。
 */
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class StatsTrendResponse {

    /** 范围编码：7d / 30d / 90d / custom */
    private String range;

    /** 范围天数（含首尾） */
    private long rangeDays;

    /** 开始日期（含） */
    private LocalDate from;

    /** 结束日期（含） */
    private LocalDate to;

    /** 按日期升序的趋势数据 */
    private List<StatsTrendPointResponse> trend;
}
