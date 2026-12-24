package com.openjiuwen.governance.service;

import com.openjiuwen.common.audit.AuditLogWriter;
import com.openjiuwen.common.constant.TimeConstants;
import com.openjiuwen.common.enums.AuditObjectType;
import com.openjiuwen.common.enums.AuditSource;
import com.openjiuwen.common.enums.AuditStatus;
import com.openjiuwen.common.event.AuditEvent;
import com.openjiuwen.common.security.AccessPrincipal;
import com.openjiuwen.governance.dto.StatsOverviewResponse;
import com.openjiuwen.governance.dto.StatsTopItemResponse;
import com.openjiuwen.governance.dto.StatsTopResponse;
import com.openjiuwen.governance.dto.StatsTrendPointResponse;
import com.openjiuwen.governance.dto.StatsTrendResponse;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.util.StringUtils;

import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.TimeUnit;

/**
 * 统计看板 CSV 导出服务。
 *
 * <p>导出内容包含统计范围、全量概览、逐日访问趋势以及资产/群组/访问密钥三个 Top 排行。
 * 导出是敏感操作，成功或失败均通过 common {@code AuditLogWriter} 写 {@code stats.export} 审计。
 */
@Service
public class StatsExportService {

    private static final Logger log = LoggerFactory.getLogger(StatsExportService.class);

    /** CSV 时间格式 */
    private static final DateTimeFormatter CSV_TIME_FORMATTER =
            DateTimeFormatter.ofPattern(TimeConstants.DATE_TIME_PATTERN);

    /** 审计操作类型 */
    private static final String AUDIT_OPERATION = "stats.export";

    /** 审计对象 ID */
    private static final String AUDIT_OBJECT_ID = "stats";

    /** 审计对象名称 */
    private static final String AUDIT_OBJECT_NAME = "统计看板";

    private final StatsQueryService statsQueryService;

    private final AuditLogWriter auditLogWriter;

    /**
     * 构造统计导出服务。
     *
     * @param statsQueryService 统计查询服务
     * @param auditLogWriter    审计日志写入服务
     */
    public StatsExportService(StatsQueryService statsQueryService, AuditLogWriter auditLogWriter) {
        this.statsQueryService = statsQueryService;
        this.auditLogWriter = auditLogWriter;
    }

    /**
     * 生成统计 CSV。
     *
     * @param range     范围：7d / 30d / 90d / custom；为空默认 7d
     * @param from      自定义开始日期
     * @param to        自定义结束日期
     * @param limit     Top 条数，默认 10、最大 50
     * @param principal 当前操作人
     * @return CSV 字节（UTF-8 BOM）
     */
    public byte[] exportCsv(String range, String from, String to, Integer limit, AccessPrincipal principal) {
        long startNanos = System.nanoTime();
        boolean success = false;
        try {
            StatsTimeRangeResolver.Window window = StatsTimeRangeResolver.require(range, from, to);
            StatsOverviewResponse overview = statsQueryService.getOverview();
            StatsTrendResponse trend = statsQueryService.getTrend(window);
            StatsTopResponse assetTop = statsQueryService.getTop("asset", limit, window);
            StatsTopResponse groupTop = statsQueryService.getTop("group", limit, window);
            StatsTopResponse keyTop = statsQueryService.getTop("key", limit, window);
            byte[] csv = buildCsv(window, overview, trend, assetTop, groupTop, keyTop);
            success = true;
            return csv;
        } finally {
            writeAudit(principal, success, startNanos);
        }
    }

    /**
     * 构造 CSV 字节。
     *
     * @param window   统计窗口
     * @param overview 概览
     * @param trend    趋势
     * @param assetTop 资产 Top
     * @param groupTop 群组 Top
     * @param keyTop   密钥 Top
     * @return CSV 字节
     */
    private byte[] buildCsv(StatsTimeRangeResolver.Window window, StatsOverviewResponse overview,
                            StatsTrendResponse trend, StatsTopResponse assetTop, StatsTopResponse groupTop,
                            StatsTopResponse keyTop) {
        StringBuilder builder = new StringBuilder();
        // UTF-8 BOM，便于 Excel 直接打开不乱码
        builder.append('\uFEFF');

        appendRow(builder, "统计范围");
        appendRow(builder, "开始日期", String.valueOf(window.from()));
        appendRow(builder, "结束日期", String.valueOf(window.to()));
        appendRow(builder, "统计天数", String.valueOf(window.rangeDays()));
        appendRow(builder, "范围", window.range());
        appendBlank(builder);

        appendRow(builder, "全量统计概览");
        appendRow(builder, "指标", "数值");
        appendRow(builder, "资产总数", String.valueOf(overview.getTotalAssets()));
        appendRow(builder, "已发布资产", String.valueOf(overview.getPublished()));
        appendRow(builder, "待审核", String.valueOf(overview.getPending()));
        appendRow(builder, "群组总数", String.valueOf(overview.getTotalGroups()));
        appendRow(builder, "访问密钥总数", String.valueOf(overview.getTotalAccessKeys()));
        appendRow(builder, "下载总量", String.valueOf(overview.getTotalDownloads()));
        appendRow(builder, "浏览总量", String.valueOf(overview.getTotalViews()));
        appendRow(builder, "平均评分", formatDouble(overview.getAvgRating()));
        appendRow(builder, "评分总数", String.valueOf(overview.getTotalRatings()));
        appendRow(builder, "待处理反馈", String.valueOf(overview.getFeedbackOpen()));
        appendBlank(builder);

        appendRow(builder, "访问趋势");
        appendRow(builder, "日期", "下载量", "浏览量", "新增资产", "新增群组");
        if (trend.getTrend() != null) {
            for (StatsTrendPointResponse point : trend.getTrend()) {
                appendRow(builder, String.valueOf(point.getDate()), String.valueOf(point.getDownloads()),
                        String.valueOf(point.getViews()), String.valueOf(point.getNewAssets()),
                        String.valueOf(point.getNewGroups()));
            }
        }
        appendBlank(builder);

        appendRow(builder, "Top 资产");
        appendRow(builder, "排名", "资产ID", "显示名", "包名", "类型", "生命周期", "下载量", "浏览量",
                "评分", "评分数", "创建时间");
        for (StatsTopItemResponse item : assetTop.getTop()) {
            appendRow(builder, String.valueOf(item.getRank()), item.getAssetId(), item.getDisplayName(),
                    item.getName(), item.getAssetType(), item.getLifecycle(), String.valueOf(item.getDownloads()),
                    String.valueOf(item.getViews()), formatDouble(item.getRating()),
                    String.valueOf(item.getRatingCount()), formatTime(item.getCreateTime()));
        }
        appendBlank(builder);

        appendRow(builder, "Top 群组");
        appendRow(builder, "排名", "群组ID", "群组名称", "群组类型", "成员数", "授权数", "密钥数",
                "下载量", "浏览量", "创建时间");
        for (StatsTopItemResponse item : groupTop.getTop()) {
            appendRow(builder, String.valueOf(item.getRank()), item.getGroupId(), item.getName(),
                    item.getGroupType(), String.valueOf(item.getMemberCount()),
                    String.valueOf(item.getGrantCount()), String.valueOf(item.getKeyCount()),
                    String.valueOf(item.getDownloads()), String.valueOf(item.getViews()),
                    formatTime(item.getCreateTime()));
        }
        appendBlank(builder);

        appendRow(builder, "Top 密钥");
        appendRow(builder, "排名", "密钥ID", "群组ID", "群组名称", "密钥名称", "创建人", "最近使用时间",
                "创建时间");
        for (StatsTopItemResponse item : keyTop.getTop()) {
            appendRow(builder, String.valueOf(item.getRank()), item.getAccessKeyId(), item.getGroupId(),
                    item.getGroupName(), item.getName(), item.getCreatedBy(),
                    formatTime(item.getLastUsedAt()), formatTime(item.getCreateTime()));
        }
        return builder.toString().getBytes(java.nio.charset.StandardCharsets.UTF_8);
    }

    /**
     * 追加一行 CSV。
     *
     * @param builder 字符串构造器
     * @param cells   单元格
     */
    private void appendRow(StringBuilder builder, String... cells) {
        for (int i = 0; i < cells.length; i++) {
            if (i > 0) {
                builder.append(',');
            }
            builder.append(csvCell(cells[i]));
        }
        builder.append("\r\n");
    }

    /**
     * 追加空行。
     *
     * @param builder 字符串构造器
     */
    private void appendBlank(StringBuilder builder) {
        builder.append("\r\n");
    }

    /**
     * 清洗 CSV 单元格并防止 Excel 公式注入。
     *
     * @param value 原始值
     * @return 安全单元格
     */
    private String csvCell(String value) {
        if (value == null) {
            return "";
        }
        String cleaned = value.replaceAll("[\\r\\n\\t]+", " ").trim();
        if (!cleaned.isEmpty() && "=+-@".indexOf(cleaned.charAt(0)) >= 0) {
            cleaned = "'" + cleaned;
        }
        if (cleaned.contains(",") || cleaned.contains("\"")) {
            return "\"" + cleaned.replace("\"", "\"\"") + "\"";
        }
        return cleaned;
    }

    /**
     * 格式化评分。
     *
     * @param value 评分
     * @return 两位小数字符串
     */
    private String formatDouble(double value) {
        if (Double.isNaN(value) || Double.isInfinite(value)) {
            return "0.00";
        }
        return String.format(Locale.ROOT, "%.2f", value);
    }

    /**
     * 格式化时间。
     *
     * @param value 时间
     * @return 格式化时间；null 返回空字符串
     */
    private String formatTime(LocalDateTime value) {
        return value == null ? "" : value.format(CSV_TIME_FORMATTER);
    }

    /**
     * 写入导出审计；审计失败只记录告警，不影响导出结果。
     *
     * @param principal  当前操作人
     * @param success    是否成功
     * @param startNanos 开始纳秒
     */
    private void writeAudit(AccessPrincipal principal, boolean success, long startNanos) {
        long durationMs = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - startNanos);
        AuditEvent event = AuditEvent.builder()
                .objectType(AuditObjectType.CONFIG.getCode())
                .objectId(AUDIT_OBJECT_ID)
                .objectName(AUDIT_OBJECT_NAME)
                .operationType(AUDIT_OPERATION)
                .status(success ? AuditStatus.SUCCESS.getCode() : AuditStatus.FAILED.getCode())
                .operatorId(principal == null ? null : principal.getUserId())
                .operatorName(resolveOperatorName(principal))
                .source(AuditSource.WEB.getCode())
                .durationMs((int) Math.min(Integer.MAX_VALUE, durationMs))
                .createTime(LocalDateTime.now(TimeConstants.ZONE))
                .build();
        try {
            auditLogWriter.write(event);
        } catch (RuntimeException ex) {
            log.error("写入统计导出审计失败", ex);
        }
    }

    /**
     * 解析操作人显示名。
     *
     * @param principal 当前操作人
     * @return 显示名；匿名返回 null
     */
    private String resolveOperatorName(AccessPrincipal principal) {
        if (principal == null) {
            return null;
        }
        if (StringUtils.hasText(principal.getName())) {
            return principal.getName();
        }
        if (StringUtils.hasText(principal.getLogin())) {
            return principal.getLogin();
        }
        return principal.getUserId();
    }
}
