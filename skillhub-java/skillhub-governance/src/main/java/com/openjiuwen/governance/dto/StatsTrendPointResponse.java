package com.openjiuwen.governance.dto;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.time.LocalDate;

/**
 * 统计趋势单日数据点。
 */
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class StatsTrendPointResponse {

    /** 日期 */
    private LocalDate date;

    /** 当日下载次数 */
    private long downloads;

    /** 当日浏览次数 */
    private long views;

    /** 当日新增资产数 */
    private long newAssets;

    /** 当日新增群组数 */
    private long newGroups;
}
