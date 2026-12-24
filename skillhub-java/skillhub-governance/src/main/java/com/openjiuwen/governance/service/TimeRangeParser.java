package com.openjiuwen.governance.service;

import com.openjiuwen.common.constant.TimeConstants;
import com.openjiuwen.common.error.BizException;
import com.openjiuwen.common.error.CommonErrorCode;

import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.LocalTime;
import java.time.OffsetDateTime;
import java.time.format.DateTimeFormatter;
import java.time.format.DateTimeParseException;
import java.util.List;

/**
 * 时间筛选参数解析工具。
 *
 * <p>支持日期（yyyy-MM-dd / yyyyMMdd）、日期时间（yyyy-MM-dd HH:mm:ss、
 * yyyy-MM-dd'T'HH:mm:ss）以及 epoch 秒/毫秒数字字符串。日期型参数在作为开始时间时取
 * 00:00:00，作为结束时间时取当日最后一纳秒。
 */
final class TimeRangeParser {

    /** 支持的日期时间格式 */
    private static final List<DateTimeFormatter> DATE_TIME_FORMATTERS = List.of(
            DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss"),
            DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss.SSS"),
            DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm"),
            DateTimeFormatter.ISO_LOCAL_DATE_TIME
    );

    /** 8 位日期格式 */
    private static final DateTimeFormatter COMPACT_DATE_FORMATTER = DateTimeFormatter.ofPattern("yyyyMMdd");

    private TimeRangeParser() {
    }

    /**
     * 解析日期时间。
     *
     * @param raw       原始值
     * @param endOfDay  原始值为纯日期时，是否取当日最后一纳秒
     * @return 日期时间；原始值为空返回 null
     */
    static LocalDateTime parseDateTime(String raw, boolean endOfDay) {
        String value = normalize(raw);
        if (value == null) {
            return null;
        }
        LocalDate dateOnly = tryParseDateOnly(value);
        if (dateOnly != null) {
            return endOfDay ? dateOnly.atTime(LocalTime.MAX) : dateOnly.atStartOfDay();
        }
        LocalDateTime epoch = tryParseEpoch(value);
        if (epoch != null) {
            return epoch;
        }
        for (DateTimeFormatter formatter : DATE_TIME_FORMATTERS) {
            try {
                return LocalDateTime.parse(value, formatter);
            } catch (DateTimeParseException ignored) {
                // 继续尝试其他格式
            }
        }
        try {
            return OffsetDateTime.parse(value, DateTimeFormatter.ISO_OFFSET_DATE_TIME)
                    .atZoneSameInstant(TimeConstants.ZONE)
                    .toLocalDateTime();
        } catch (DateTimeParseException ignored) {
            // 继续尝试 Instant
        }
        try {
            return Instant.parse(value).atZone(TimeConstants.ZONE).toLocalDateTime();
        } catch (DateTimeParseException ex) {
            throw new BizException(CommonErrorCode.PARAM_INVALID, "时间格式不正确: " + raw);
        }
    }

    /**
     * 解析日期。
     *
     * @param raw 原始值
     * @return 日期；原始值为空返回 null
     */
    static LocalDate parseDate(String raw) {
        LocalDateTime dateTime = parseDateTime(raw, false);
        return dateTime == null ? null : dateTime.toLocalDate();
    }

    /**
     * 尝试解析纯日期。
     *
     * @param value 去空白后的值
     * @return 日期；非纯日期返回 null
     */
    private static LocalDate tryParseDateOnly(String value) {
        try {
            if (value.matches("\\d{4}-\\d{2}-\\d{2}")) {
                return LocalDate.parse(value, DateTimeFormatter.ISO_LOCAL_DATE);
            }
            if (value.matches("\\d{8}")) {
                return LocalDate.parse(value, COMPACT_DATE_FORMATTER);
            }
        } catch (DateTimeParseException ignored) {
            // 交给后续格式解析
        }
        return null;
    }

    /**
     * 尝试解析 epoch 秒/毫秒。
     *
     * @param value 去空白后的值
     * @return 日期时间；非 epoch 数字返回 null
     */
    private static LocalDateTime tryParseEpoch(String value) {
        if (!value.matches("\\d{10,13}")) {
            return null;
        }
        try {
            long number = Long.parseLong(value);
            long epochMillis = value.length() == 10 ? number * 1000L : number;
            return Instant.ofEpochMilli(epochMillis)
                    .atZone(TimeConstants.ZONE)
                    .toLocalDateTime();
        } catch (NumberFormatException ignored) {
            return null;
        }
    }

    /**
     * 去空白，空字符串返回 null。
     *
     * @param raw 原始值
     * @return 去空白后的值
     */
    private static String normalize(String raw) {
        if (raw == null) {
            return null;
        }
        String value = raw.trim();
        return value.isEmpty() ? null : value;
    }
}
