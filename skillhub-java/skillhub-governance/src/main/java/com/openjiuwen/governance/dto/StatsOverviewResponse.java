package com.openjiuwen.governance.dto;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.time.LocalDateTime;

/**
 * 统计概览响应。
 *
 * <p>资产、群组、下载、浏览、评分等全局指标；待审核数与待处理反馈数用于运营提醒。
 */
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class StatsOverviewResponse {

    /** 资产总数 */
    private long totalAssets;

    /** 已发布资产数（lifecycle=published） */
    private long published;

    /** 待审核/扫描中的审核记录数 */
    private long pending;

    /** 群组总数 */
    private long totalGroups;

    /** 群组访问密钥总数 */
    private long totalAccessKeys;

    /** 下载总次数 */
    private long totalDownloads;

    /** 浏览总次数 */
    private long totalViews;

    /** 平均评分（无评分时为 0） */
    private double avgRating;

    /** 评分总数 */
    private long totalRatings;

    /** 待处理反馈数（status=open） */
    private long feedbackOpen;

    /** 统计生成时间（北京时间） */
    private LocalDateTime generatedAt;
}
