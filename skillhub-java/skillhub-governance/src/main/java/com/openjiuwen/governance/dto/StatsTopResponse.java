package com.openjiuwen.governance.dto;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.time.LocalDate;
import java.util.List;

/**
 * 统计 Top 响应。
 */
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class StatsTopResponse {

    /** 排行维度：asset / group / key */
    private String dimension;

    /** 排行指标：downloads（资产/群组）或 lastUsedAt（密钥） */
    private String metric;

    /** 返回条数上限 */
    private long limit;

    /** 范围编码：all / 7d / 30d / 90d / custom */
    private String range;

    /** 开始日期（仅范围查询时有值） */
    private LocalDate from;

    /** 结束日期（仅范围查询时有值） */
    private LocalDate to;

    /** 排行列表 */
    private List<StatsTopItemResponse> top;
}
