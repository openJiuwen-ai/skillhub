package com.openjiuwen.governance.service;

import com.openjiuwen.common.constant.TimeConstants;
import com.openjiuwen.common.error.BizException;
import com.openjiuwen.common.error.CommonErrorCode;
import org.springframework.util.StringUtils;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.temporal.ChronoUnit;
import java.util.Locale;

/**
 * 统计看板时间范围解析工具。
 *
 * <p>趋势与导出支持 {@code 7d/30d/90d} 预设及自定义 {@code from/to}；Top 查询把空范围视为
 * 全部时间。自定义与预设范围最多 366 天（含首尾）。
 */
final class StatsTimeRangeResolver {

    /** 统计最大时间跨度（天，含首尾） */
    private static final int MAX_RANGE_DAYS = 366;

    /** 默认近 7 天 */
    private static final int DEFAULT_DAYS = 7;

    private StatsTimeRangeResolver() {
    }

    /**
     * 解析必须存在的统计范围；未传时默认近 7 天。
     *
     * @param range 预设范围
     * @param from  自定义开始日期
     * @param to    自定义结束日期
     * @return 统计窗口
     */
    static Window require(String range, String from, String to) {
        Window window = resolve(range, from, to, false);
        return window != null ? window : preset(DEFAULT_DAYS, DEFAULT_DAYS + "d");
    }

    /**
     * 解析可选统计范围；未传时返回 null 表示全部时间。
     *
     * @param range 预设范围
     * @param from  自定义开始日期
     * @param to    自定义结束日期
     * @return 统计窗口；全部时间返回 null
     */
    static Window optional(String range, String from, String to) {
        return resolve(range, from, to, true);
    }

    /**
     * 解析统计范围。
     *
     * @param range    预设范围
     * @param from     自定义开始日期
     * @param to       自定义结束日期
     * @param allowAll 是否允许 range=all
     * @return 统计窗口；空范围返回 null
     */
    private static Window resolve(String range, String from, String to, boolean allowAll) {
        boolean hasFrom = StringUtils.hasText(from);
        boolean hasTo = StringUtils.hasText(to);
        if (hasFrom != hasTo) {
            throw new BizException(CommonErrorCode.PARAM_INVALID, "from 与 to 必须同时提供");
        }
        if (hasFrom) {
            LocalDate fromDate = TimeRangeParser.parseDate(from);
            LocalDate toDate = TimeRangeParser.parseDate(to);
            validateRange(fromDate, toDate);
            return new Window("custom", fromDate, toDate);
        }
        if (!StringUtils.hasText(range)) {
            return null;
        }
        String normalized = range.trim().toLowerCase(Locale.ROOT);
        if ("custom".equals(normalized)) {
            throw new BizException(CommonErrorCode.PARAM_INVALID, "自定义范围必须提供 from 与 to");
        }
        if ("all".equals(normalized) || "all-time".equals(normalized)) {
            if (allowAll) {
                return null;
            }
            throw new BizException(CommonErrorCode.PARAM_INVALID,
                    "统计趋势仅支持 7d、30d、90d 或自定义范围");
        }
        return switch (normalized) {
            case "7d", "7" -> preset(7, "7d");
            case "30d", "30" -> preset(30, "30d");
            case "90d", "90" -> preset(90, "90d");
            default -> throw new BizException(CommonErrorCode.PARAM_INVALID,
                    "range 仅支持 7d、30d、90d 或 custom");
        };
    }

    /**
     * 构造预设范围窗口。
     *
     * @param days    天数
     * @param range   范围编码
     * @return 统计窗口
     */
    private static Window preset(int days, String range) {
        LocalDate to = LocalDate.now(TimeConstants.ZONE);
        LocalDate from = to.minusDays(days - 1L);
        return new Window(range, from, to);
    }

    /**
     * 校验日期范围。
     *
     * @param from 开始日期
     * @param to   结束日期
     */
    private static void validateRange(LocalDate from, LocalDate to) {
        if (to.isBefore(from)) {
            throw new BizException(CommonErrorCode.PARAM_INVALID, "结束日期不能早于开始日期");
        }
        long days = ChronoUnit.DAYS.between(from, to) + 1L;
        if (days > MAX_RANGE_DAYS) {
            throw new BizException(CommonErrorCode.PARAM_INVALID,
                    "统计时间范围不能超过 " + MAX_RANGE_DAYS + " 天");
        }
    }

    /**
     * 统计时间窗口。
     *
     * @param range 范围编码：7d/30d/90d/custom
     * @param from  开始日期（含）
     * @param to    结束日期（含）
     */
    record Window(String range, LocalDate from, LocalDate to) {

        /**
         * 范围天数（含首尾）。
         *
         * @return 天数
         */
        long rangeDays() {
            return ChronoUnit.DAYS.between(from, to) + 1L;
        }

        /**
         * 开始时间（含）。
         *
         * @return 开始日期 00:00:00
         */
        LocalDateTime fromDateTime() {
            return from.atStartOfDay();
        }

        /**
         * 结束时间（不含）。
         *
         * @return 结束日期次日 00:00:00
         */
        LocalDateTime toExclusiveDateTime() {
            return to.plusDays(1).atStartOfDay();
        }
    }
}
