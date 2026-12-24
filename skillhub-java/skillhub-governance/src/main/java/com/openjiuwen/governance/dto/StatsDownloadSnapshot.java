package com.openjiuwen.governance.dto;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.List;

/**
 * 下载/浏览统计聚合快照。
 *
 * <p>由 download-stats 定时任务每小时重算并写入 Redis；统计看板读取快照作为下载/浏览
 * 聚合值，快照缺失或 Redis 不可用时回退实时查询。
 */
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class StatsDownloadSnapshot {

    /** 快照生成时间（北京时间） */
    private LocalDateTime generatedAt;

    /** 日聚合开始日期（含） */
    private LocalDate from;

    /** 日聚合结束日期（含） */
    private LocalDate to;

    /** 下载总次数（全量） */
    private long totalDownloads;

    /** 浏览总次数（全量） */
    private long totalViews;

    /** 最近 90 天按日聚合 */
    private List<StatsDownloadDaily> daily;
}
