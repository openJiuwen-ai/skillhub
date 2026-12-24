package com.openjiuwen.governance.service;

import com.openjiuwen.common.constant.TimeConstants;
import com.openjiuwen.common.error.BizException;
import com.openjiuwen.common.error.CommonErrorCode;
import com.openjiuwen.common.redis.RedisClient;
import com.openjiuwen.governance.dto.StatsDownloadDaily;
import com.openjiuwen.governance.dto.StatsDownloadSnapshot;
import com.openjiuwen.governance.dto.StatsOverviewResponse;
import com.openjiuwen.governance.dto.StatsTopItemResponse;
import com.openjiuwen.governance.dto.StatsTopResponse;
import com.openjiuwen.governance.dto.StatsTrendPointResponse;
import com.openjiuwen.governance.dto.StatsTrendResponse;
import com.openjiuwen.governance.mapper.StatsDailyCount;
import com.openjiuwen.governance.mapper.StatsMapper;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;
import org.springframework.util.StringUtils;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * 统计看板只读查询服务。
 *
 * <p>概览聚合全量指标；趋势按 7/30/90 天或自定义范围输出逐日下载/浏览/新增资产/新增群组；
 * Top 支持资产、群组、访问密钥三个维度。概览为全量累计，Top 可按范围筛选。
 */
@Service
public class StatsQueryService {

    private static final Logger log = LoggerFactory.getLogger(StatsQueryService.class);

    /** 默认 Top 条数 */
    private static final int DEFAULT_TOP_LIMIT = 10;

    /** Top 条数上限 */
    private static final int MAX_TOP_LIMIT = 50;

    private final StatsMapper statsMapper;

    private final RedisClient redisClient;

    /**
     * 构造统计查询服务（无 Redis 快照，供单元测试或非缓存场景使用）。
     *
     * @param statsMapper 统计只读 Mapper
     */
    public StatsQueryService(StatsMapper statsMapper) {
        this(statsMapper, null);
    }

    /**
     * 构造统计查询服务。
     *
     * @param statsMapper 统计只读 Mapper
     * @param redisClient Redis 客户端，用于读取下载/浏览聚合快照
     */
    @Autowired
    public StatsQueryService(StatsMapper statsMapper, RedisClient redisClient) {
        this.statsMapper = statsMapper;
        this.redisClient = redisClient;
    }

    /**
     * 查询全局统计概览。
     *
     * @return 概览指标
     */
    public StatsOverviewResponse getOverview() {
        StatsOverviewResponse overview = statsMapper.selectOverview();
        if (overview == null) {
            overview = StatsOverviewResponse.builder().build();
        }
        StatsDownloadSnapshot snapshot = readSnapshot();
        if (snapshot != null) {
            overview.setTotalDownloads(snapshot.getTotalDownloads());
            overview.setTotalViews(snapshot.getTotalViews());
        }
        overview.setAvgRating(roundRating(overview.getAvgRating()));
        overview.setGeneratedAt(LocalDateTime.now(TimeConstants.ZONE));
        return overview;
    }

    /**
     * 查询统计趋势。
     *
     * @param range 范围：7d / 30d / 90d / custom；为空默认 7d
     * @param from  自定义开始日期
     * @param to    自定义结束日期
     * @return 趋势数据
     */
    public StatsTrendResponse getTrend(String range, String from, String to) {
        return getTrend(StatsTimeRangeResolver.require(range, from, to));
    }

    /**
     * 查询已解析时间窗口的统计趋势。
     *
     * @param window 统计窗口
     * @return 趋势数据
     */
    StatsTrendResponse getTrend(StatsTimeRangeResolver.Window window) {
        LocalDateTime fromTime = window.fromDateTime();
        LocalDateTime toExclusive = window.toExclusiveDateTime();
        Map<LocalDate, Long> downloads = toCountMap(statsMapper.countDownloadsByDay(fromTime, toExclusive));
        Map<LocalDate, Long> views = toCountMap(statsMapper.countViewsByDay(fromTime, toExclusive));
        Map<LocalDate, Long> newAssets = toCountMap(statsMapper.countNewAssetsByDay(fromTime, toExclusive));
        Map<LocalDate, Long> newGroups = toCountMap(statsMapper.countNewGroupsByDay(fromTime, toExclusive));
        Map<LocalDate, StatsDownloadDaily> snapshotDaily = toSnapshotDailyMap(readSnapshot());

        List<StatsTrendPointResponse> trend = new ArrayList<>();
        for (LocalDate date = window.from(); !date.isAfter(window.to()); date = date.plusDays(1)) {
            StatsDownloadDaily cached = snapshotDaily.get(date);
            trend.add(StatsTrendPointResponse.builder()
                    .date(date)
                    .downloads(cached != null ? cached.getDownloads() : downloads.getOrDefault(date, 0L))
                    .views(cached != null ? cached.getViews() : views.getOrDefault(date, 0L))
                    .newAssets(newAssets.getOrDefault(date, 0L))
                    .newGroups(newGroups.getOrDefault(date, 0L))
                    .build());
        }
        return StatsTrendResponse.builder()
                .range(window.range())
                .rangeDays(window.rangeDays())
                .from(window.from())
                .to(window.to())
                .trend(trend)
                .build();
    }

    /**
     * 查询统计 Top 排行。
     *
     * @param dimension 维度：asset / group / key；为空默认 asset
     * @param limit     返回条数，默认 10、最大 50
     * @param range     范围：7d / 30d / 90d / custom / all；为空表示全部时间
     * @param from      自定义开始日期
     * @param to        自定义结束日期
     * @return Top 排行
     */
    public StatsTopResponse getTop(String dimension, Integer limit, String range, String from, String to) {
        return getTop(dimension, limit, StatsTimeRangeResolver.optional(range, from, to));
    }

    /**
     * 查询已解析时间窗口的统计 Top。
     *
     * @param dimension 维度
     * @param limit     返回条数
     * @param window    统计窗口；null 表示全部时间
     * @return Top 排行
     */
    StatsTopResponse getTop(String dimension, Integer limit, StatsTimeRangeResolver.Window window) {
        String normalizedDimension = normalizeDimension(dimension);
        int normalizedLimit = normalizeLimit(limit);
        LocalDateTime fromTime = window == null ? null : window.fromDateTime();
        LocalDateTime toExclusive = window == null ? null : window.toExclusiveDateTime();

        List<StatsTopItemResponse> top = switch (normalizedDimension) {
            case "group" -> statsMapper.selectTopGroups(fromTime, toExclusive, normalizedLimit);
            case "key" -> statsMapper.selectTopKeys(fromTime, toExclusive, normalizedLimit);
            default -> statsMapper.selectTopAssets(fromTime, toExclusive, normalizedLimit);
        };
        List<StatsTopItemResponse> items = top == null ? Collections.emptyList() : new ArrayList<>(top);
        for (int i = 0; i < items.size(); i++) {
            StatsTopItemResponse item = items.get(i);
            item.setRank(i + 1L);
            item.setDimension(normalizedDimension);
        }
        return StatsTopResponse.builder()
                .dimension(normalizedDimension)
                .metric("key".equals(normalizedDimension) ? "lastUsedAt" : "downloads")
                .limit(normalizedLimit)
                .range(window == null ? "all" : window.range())
                .from(window == null ? null : window.from())
                .to(window == null ? null : window.to())
                .top(items)
                .build();
    }

    /**
     * 读取下载/浏览聚合快照；快照不存在或 Redis 异常时返回 null。
     *
     * @return 聚合快照
     */
    private StatsDownloadSnapshot readSnapshot() {
        if (redisClient == null) {
            return null;
        }
        try {
            return redisClient.getObject(DownloadStatsAggregateService.SNAPSHOT_KEY, StatsDownloadSnapshot.class);
        } catch (RuntimeException ex) {
            log.warn("读取下载/浏览统计聚合快照失败，回退实时查询", ex);
            return null;
        }
    }

    /**
     * 快照日聚合转日期 Map。
     *
     * @param snapshot 聚合快照
     * @return 日期到日聚合的映射
     */
    private Map<LocalDate, StatsDownloadDaily> toSnapshotDailyMap(StatsDownloadSnapshot snapshot) {
        Map<LocalDate, StatsDownloadDaily> result = new HashMap<>();
        if (snapshot == null || snapshot.getDaily() == null) {
            return result;
        }
        for (StatsDownloadDaily daily : snapshot.getDaily()) {
            if (daily != null && daily.getDate() != null) {
                result.put(daily.getDate(), daily);
            }
        }
        return result;
    }

    /**
     * 按日计数行转为日期 Map。
     *
     * @param rows 按日计数行
     * @return 日期到数量的映射
     */
    private Map<LocalDate, Long> toCountMap(List<StatsDailyCount> rows) {
        Map<LocalDate, Long> result = new HashMap<>();
        if (rows == null) {
            return result;
        }
        for (StatsDailyCount row : rows) {
            if (row == null || !StringUtils.hasText(row.getDay())) {
                continue;
            }
            result.put(LocalDate.parse(row.getDay()), row.getCount());
        }
        return result;
    }

    /**
     * 规范化 Top 维度。
     *
     * @param dimension 原始维度
     * @return asset / group / key
     */
    private String normalizeDimension(String dimension) {
        if (!StringUtils.hasText(dimension)) {
            return "asset";
        }
        String normalized = dimension.trim().toLowerCase(Locale.ROOT);
        return switch (normalized) {
            case "asset", "assets" -> "asset";
            case "group", "groups" -> "group";
            case "key", "keys", "accesskey", "access-key", "access_key" -> "key";
            default -> throw new BizException(CommonErrorCode.PARAM_INVALID,
                    "dimension 仅支持 asset、group 或 key");
        };
    }

    /**
     * 规范化 Top 条数。
     *
     * @param limit 原始条数
     * @return 规范化条数
     */
    private int normalizeLimit(Integer limit) {
        if (limit == null || limit < 1) {
            return DEFAULT_TOP_LIMIT;
        }
        return Math.min(limit, MAX_TOP_LIMIT);
    }

    /**
     * 评分保留两位小数。
     *
     * @param value 原始评分
     * @return 两位小数评分
     */
    private double roundRating(double value) {
        if (Double.isNaN(value) || Double.isInfinite(value)) {
            return 0.0;
        }
        return Math.round(value * 100.0) / 100.0;
    }
}
