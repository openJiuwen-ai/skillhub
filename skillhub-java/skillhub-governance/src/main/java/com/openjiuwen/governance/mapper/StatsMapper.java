package com.openjiuwen.governance.mapper;

import com.openjiuwen.governance.dto.StatsOverviewResponse;
import com.openjiuwen.governance.dto.StatsTopItemResponse;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;

import java.time.LocalDateTime;
import java.util.List;

/**
 * 统计看板只读查询 Mapper。
 *
 * <p>统计需要聚合资产、群组、下载、浏览与评分等跨模块数据；本 Mapper 只做只读聚合，
 * 不写任何跨模块表。复杂 SQL 位于 resources/mapper/StatsMapper.xml。
 */
@Mapper
public interface StatsMapper {

    /**
     * 查询全局统计概览。
     *
     * @return 概览指标
     */
    StatsOverviewResponse selectOverview();

    /**
     * 按日统计下载量。
     *
     * @param from        开始时间（含）
     * @param toExclusive 结束时间（不含）
     * @return 按日计数
     */
    List<StatsDailyCount> countDownloadsByDay(@Param("from") LocalDateTime from,
                                              @Param("toExclusive") LocalDateTime toExclusive);

    /**
     * 按日统计浏览量。
     *
     * @param from        开始时间（含）
     * @param toExclusive 结束时间（不含）
     * @return 按日计数
     */
    List<StatsDailyCount> countViewsByDay(@Param("from") LocalDateTime from,
                                          @Param("toExclusive") LocalDateTime toExclusive);

    /**
     * 按日统计新增资产数。
     *
     * @param from        开始时间（含）
     * @param toExclusive 结束时间（不含）
     * @return 按日计数
     */
    List<StatsDailyCount> countNewAssetsByDay(@Param("from") LocalDateTime from,
                                              @Param("toExclusive") LocalDateTime toExclusive);

    /**
     * 按日统计新增群组数。
     *
     * @param from        开始时间（含）
     * @param toExclusive 结束时间（不含）
     * @return 按日计数
     */
    List<StatsDailyCount> countNewGroupsByDay(@Param("from") LocalDateTime from,
                                              @Param("toExclusive") LocalDateTime toExclusive);

    /**
     * 查询资产 Top 排行（按下载量）。
     *
     * @param from        开始时间（含），可为空
     * @param toExclusive 结束时间（不含），可为空
     * @param limit       返回条数
     * @return 资产排行
     */
    List<StatsTopItemResponse> selectTopAssets(@Param("from") LocalDateTime from,
                                               @Param("toExclusive") LocalDateTime toExclusive,
                                               @Param("limit") int limit);

    /**
     * 查询群组 Top 排行（按授权资产下载量）。
     *
     * @param from        开始时间（含），可为空
     * @param toExclusive 结束时间（不含），可为空
     * @param limit       返回条数
     * @return 群组排行
     */
    List<StatsTopItemResponse> selectTopGroups(@Param("from") LocalDateTime from,
                                               @Param("toExclusive") LocalDateTime toExclusive,
                                               @Param("limit") int limit);

    /**
     * 查询访问密钥 Top 排行（按最近使用时间）。
     *
     * @param from        开始时间（含），可为空
     * @param toExclusive 结束时间（不含），可为空
     * @param limit       返回条数
     * @return 密钥排行
     */
    List<StatsTopItemResponse> selectTopKeys(@Param("from") LocalDateTime from,
                                             @Param("toExclusive") LocalDateTime toExclusive,
                                             @Param("limit") int limit);
}
