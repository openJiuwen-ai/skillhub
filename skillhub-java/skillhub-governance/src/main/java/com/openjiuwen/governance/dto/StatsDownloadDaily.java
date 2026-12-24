package com.openjiuwen.governance.dto;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.time.LocalDate;

/**
 * 下载/浏览按日聚合值。
 */
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class StatsDownloadDaily {

    /** 日期 */
    private LocalDate date;

    /** 当日下载次数 */
    private long downloads;

    /** 当日浏览次数 */
    private long views;
}
