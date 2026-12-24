package com.openjiuwen.governance.service;

import com.openjiuwen.common.constant.TimeConstants;
import com.openjiuwen.common.redis.RedisClient;
import com.openjiuwen.common.redis.RedisKeyConstants;
import com.openjiuwen.common.scheduler.SchedulerTaskDefinition;
import com.openjiuwen.common.scheduler.SchedulerTaskExecutor;
import com.openjiuwen.governance.dto.StatsDownloadDaily;
import com.openjiuwen.governance.dto.StatsDownloadSnapshot;
import com.openjiuwen.governance.dto.StatsOverviewResponse;
import com.openjiuwen.governance.mapper.StatsDailyCount;
import com.openjiuwen.governance.mapper.StatsMapper;
import jakarta.annotation.PostConstruct;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.util.StringUtils;

import java.time.Duration;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * 下载/浏览统计聚合补算任务。
 *
 * <p>设计约定不新增统计表、不落缓存计数列，但统计看板需要下载/浏览聚合值。本任务每小时
 * 重算全量下载/浏览总量与最近 90 天按日聚合，写入 Redis 快照供统计看板读取；快照缺失或
 * Redis 读取失败时统计看板回退实时查询。
 */
@Service
public class DownloadStatsAggregateService {

    private static final Logger log = LoggerFactory.getLogger(DownloadStatsAggregateService.class);

    /** 任务 ID */
    public static final String TASK_ID = "download-stats";

    /** 每小时补算 cron */
    public static final String TASK_CRON = "0 0 * * * *";

    /** 任务定义 */
    public static final SchedulerTaskDefinition TASK_DEFINITION = SchedulerTaskDefinition.builder()
            .taskId(TASK_ID)
            .name("下载/浏览统计补算")
            .cron(TASK_CRON)
            .lockAtMostFor(Duration.ofMinutes(10))
            .description("每小时重算下载/浏览聚合数据并写入 Redis 快照")
            .build();

    /** 快照覆盖天数 */
    private static final int SNAPSHOT_DAYS = 90;

    /** 快照有效期（小时） */
    private static final Duration SNAPSHOT_TTL = Duration.ofHours(2);

    /** 统计聚合快照 Redis key */
    public static final String SNAPSHOT_KEY = RedisKeyConstants.GOVERNANCE_DOWNLOAD_STATS_SNAPSHOT;

    private final StatsMapper statsMapper;

    private final RedisClient redisClient;

    private final SchedulerTaskExecutor schedulerTaskExecutor;

    /**
     * 构造下载/浏览统计补算任务。
     *
     * @param statsMapper           统计只读 Mapper
     * @param redisClient           Redis 客户端
     * @param schedulerTaskExecutor 定时任务执行器
     */
    public DownloadStatsAggregateService(StatsMapper statsMapper, RedisClient redisClient,
                                         SchedulerTaskExecutor schedulerTaskExecutor) {
        this.statsMapper = statsMapper;
        this.redisClient = redisClient;
        this.schedulerTaskExecutor = schedulerTaskExecutor;
    }

    /**
     * 应用启动时登记任务定义。
     */
    @PostConstruct
    public void registerScheduledTask() {
        schedulerTaskExecutor.register(TASK_DEFINITION);
    }

    /**
     * 每小时触发一次下载/浏览统计聚合补算。
     */
    @Scheduled(cron = TASK_CRON, zone = TimeConstants.ZONE_ID)
    public void scheduledRecompute() {
        schedulerTaskExecutor.execute(TASK_DEFINITION, this::recomputeSnapshot);
    }

    /**
     * 重算下载/浏览聚合快照并写入 Redis。
     */
    public void recomputeSnapshot() {
        LocalDate to = LocalDate.now(TimeConstants.ZONE);
        LocalDate from = to.minusDays(SNAPSHOT_DAYS - 1L);
        LocalDateTime fromTime = from.atStartOfDay();
        LocalDateTime toExclusive = to.plusDays(1).atStartOfDay();

        StatsOverviewResponse overview = statsMapper.selectOverview();
        long totalDownloads = overview == null ? 0L : overview.getTotalDownloads();
        long totalViews = overview == null ? 0L : overview.getTotalViews();
        Map<LocalDate, Long> downloads = toCountMap(statsMapper.countDownloadsByDay(fromTime, toExclusive));
        Map<LocalDate, Long> views = toCountMap(statsMapper.countViewsByDay(fromTime, toExclusive));

        List<StatsDownloadDaily> daily = new ArrayList<>();
        for (LocalDate date = from; !date.isAfter(to); date = date.plusDays(1)) {
            daily.add(StatsDownloadDaily.builder()
                    .date(date)
                    .downloads(downloads.getOrDefault(date, 0L))
                    .views(views.getOrDefault(date, 0L))
                    .build());
        }
        StatsDownloadSnapshot snapshot = StatsDownloadSnapshot.builder()
                .generatedAt(LocalDateTime.now(TimeConstants.ZONE))
                .from(from)
                .to(to)
                .totalDownloads(totalDownloads)
                .totalViews(totalViews)
                .daily(daily)
                .build();
        redisClient.setObject(SNAPSHOT_KEY, snapshot, SNAPSHOT_TTL);
        log.info("下载/浏览统计补算完成：totalDownloads={}, totalViews={}, days={}, key={}",
                totalDownloads, totalViews, daily.size(), SNAPSHOT_KEY);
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
}
